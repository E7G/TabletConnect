// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.KeyguardManager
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
import local.tabletshare.lyra.LyraChannel
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** A grant belongs to one visible device sheet and one authenticated channel. */
internal object TextSync {
    class Grant(val id: String,val channel: LyraChannel,val test: Boolean,val context: Context,val files:Boolean=false) {
        // Reject a stale confirmation as soon as a replacement reaches the
        // link thread, even if the main thread has not redrawn the list yet.
        @Volatile var newest:ContinuityText.Item?=null
        var notice by mutableStateOf<ContinuityText.Item?>(null)
        val deadline = SystemClock.elapsedRealtime() + 300000L
        var lastSequence = -1
        var lastWrite = 0L
        var note by mutableStateOf(if(files)"在对端选中 1–7 个文件并复制，然后在这里勾选要接收的文件。所选合计最多 512 MiB，5 分钟内有效。" else if(test) "仅处理测试文字 · 发送时会覆盖本机和对端剪贴板" else "已开启 · 等待对端复制短文本")
    }
    val channels = ConcurrentHashMap<String,LyraChannel>()
    private var state by mutableStateOf<Grant?>(null)
    @Volatile private var active: Grant? = null
    var current: Grant?
        get()=state
        private set(value){active=value;state=value}
    private val marker = Regex("TC-OSS-CHECK-[A-F0-9]{8}")
    private var sequence = 0
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun live(id: String, ch: LyraChannel?): Boolean {
        val g = active ?: return false
        return g.id == id && g.channel === ch && channels[id] === ch &&
            SystemClock.elapsedRealtime() < g.deadline
    }
    fun end(id: String) {
        if(current?.id == id) current = null
    }
    fun start(context: Context,id: String,test: Boolean,files:Boolean=false): Grant? {
        val ch = channels[id] ?: return null
        val target = PeerLinks.states[id]?.takeIf { it.online }?.target ?: return null
        if (current!=null || PeerLinks.pinned(target)==null) return null
        if (files && (PeerLinks.fileClipboardRoute(target)==null || ch.lanEndpoint()==null ||
                PeerLinks.receiving || PeerLinks.synergy!=null)) return null
        if(context.getSystemService(KeyguardManager::class.java).isDeviceLocked)return null
        val grant=Grant(id,ch,test,context.applicationContext,files)
        // Claim the exact hint visible for this connection, never a newer
        // publication with a reused sequence. This still does not fetch data.
        val hint=PeerLinks.reminders[id]?.takeIf { it.channel===ch }
        if(hint!=null){
            val entry=hint.slot.take(hint.item,SystemClock.elapsedRealtime())
            if(files && entry!=null){
                grant.newest=entry
                grant.notice=entry
                grant.note=if(entry.imageCode>=0)target.kind+"复制了图片 · 可复制到平板或保存原图"
                    else target.kind+"有 "+entry.files+" 个文件待确认 · 请先查看名称和大小"
            }else if(files)grant.note="提醒已失效，请在对端重新复制文件"
        }
        PcTextSync.stop()
        current=grant
        return grant
    }
    fun sameFileGrant(grant:Grant, notice:ContinuityText.Item) =
        active===grant && grant.files && grant.newest===notice && live(grant.id,grant.channel)
    fun accept(id: String,ch: LyraChannel?,message: ByteArray) {
        val g = active ?: return
        if(!live(id,ch))return
        if(g.files){
            val next=ContinuityText.fileNotice(message) ?: return
            g.newest=next
            main.post{
                if(current===g && g.newest===next && live(id,ch)){
                    g.notice=next
                    g.note=when(next.sequence){
                        -2 -> "对端只发布了文字，未收到文件通知"
                        -3 -> "请选择 1–7 个文件单独复制，不要混入文字"
                        else -> if(next.imageCode>=0)"对端复制了图片 · 可复制到平板或保存原图"
                            else "对端复制了 "+next.files+" 个文件 · 可查看并选择接收"
                    }
                }
            }
            return
        }
        val item = ContinuityText.decode(message)
        if(item==null) {
            if(g.test) {
                val result = ContinuityText.testStatus(message)
                if(result.isNotEmpty())main.post {if(current===g)g.note=result}
            }
            return
        }
        if(g.test && !marker.matches(item.text))return
        main.post {
            if(current !== g || !live(id,ch) || g.lastSequence == item.sequence ||
                g.context.getSystemService(KeyguardManager::class.java).isDeviceLocked)return@post
            val now = SystemClock.elapsedRealtime()
            if(now-g.lastWrite<250)return@post
            g.lastSequence = item.sequence
            g.lastWrite = now
            val cm=g.context.getSystemService(ClipboardManager::class.java)
            g.note=runCatching {
                cm.setPrimaryClip(ClipData.newPlainText("跨端智联",item.text))
                if(g.test) {
                    val clip=cm.primaryClip
                    if(clip?.description?.label=="跨端智联" && clip.getItemAt(0).text?.toString()==item.text)
                        "测试文字已写入并核对：" + item.text else "已写入，暂时无法核对"
                } else "已接收短文本，可在平板上粘贴"
            }.getOrDefault("写入失败，请让当前窗口保持前台")
        }
    }
    // Outbound user-selected text is not a grant to listen for incoming clips.
    fun share(context: Context, id: String, channel: LyraChannel, text: String): Boolean {
        if (context.getSystemService(KeyguardManager::class.java).isDeviceLocked ||
            PeerLinks.states[id]?.online != true || channels[id] !== channel ||
            !ContinuityText.canShare(text)) return false
        sequence=(sequence+1)%127
        return runCatching { channel.send(ContinuityText.encode(sequence,text)) }.isSuccess
    }
    fun send(g: Grant) {
        if(g.files || g !== current || !live(g.id,g.channel))return
        if(g.context.getSystemService(KeyguardManager::class.java).isDeviceLocked)return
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
    val source=PeerLinks.states[id]?.target?.takeIf { PeerLinks.fileClipboardRoute(it)!=null }
    if(source!=null&&source.type!=1&&grant==null){
        PcTextSetting(source)
        FileReminderSetting(source)
    }
    if(grant==null){
        Text("临时接收会用对端新复制的短文本覆盖本机剪贴板。平板发送需点按，退出本页或 5 分钟后停止。",
            style=MaterialTheme.typography.bodyMedium)
        Row {
            TextButton(onClick={TextSync.start(context,id,false)}) { Text("临时接收") }
            TextButton(onClick={TextSync.start(context,id,true)}) { Text("仅测试") }
            if(source!=null)
                TextButton(onClick={
                    if(PeerLinks.lanInbox!=null || TextSync.start(context,id,false,true)==null)
                        android.widget.Toast.makeText(context,"请检查设备连接并停止其他接收",android.widget.Toast.LENGTH_SHORT).show()
                }) { Text(if(PeerLinks.reminders.containsKey(id))"查看文件提醒" else if(source.type==1)"接收手机复制的文件" else "接收${source.kind}文件") }
        }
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

