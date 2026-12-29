// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.KeyguardManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import local.tabletshare.lyra.*
import java.io.*
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

private enum class ClipAction { IMAGE, SAVE_ONE, INSPECT }

/** A file notification carries no grant to read the remote file. Fetch the manifest
 * only on demand. One tap may authorize one single-file notice, never future notices. */
@Composable internal fun ClipboardFilesPanel(g:TextSync.Grant) {
    val context=g.context
    val notice=g.notice
    val view=androidx.compose.ui.platform.LocalView.current
    val seq=notice?.sequence ?: -1
    var proofs by remember(g,notice){mutableStateOf<List<TransferProof>>(emptyList())}
    val saved=proofs.isNotEmpty()
    var action by remember(g,notice){mutableStateOf<ClipAction?>(null)}
    var copied by remember(g,notice){mutableStateOf(false)}
    val running=action!=null
    var info by remember(g,notice){mutableStateOf<List<ClipboardFile.Info>>(emptyList())}
    var selection by remember(g,notice){mutableIntStateOf(0)}
    var request by remember(g,notice){mutableStateOf<((Int) -> Unit)?>(null)}
    var note by remember(g,notice){mutableStateOf("")}
    fun start(choice:ClipAction){
        if(action!=null||notice==null||!view.hasWindowFocus()||!TextSync.sameFileGrant(g,notice))return
        info=emptyList()
        selection=0
        note=when(choice){
            ClipAction.IMAGE -> "正在请求图片信息…"
            ClipAction.SAVE_ONE -> "正在接收本次复制的单个文件"
            ClipAction.INSPECT -> "正在向对端请求文件信息"
        }
        action=choice
    }
    val selectedAction=action
    if(selectedAction!=null && notice!=null)LaunchedEffect(g,notice,selectedAction){
        val paste=selectedAction==ClipAction.IMAGE
        val prepared=AtomicReference<File?>()
        val revoked=java.util.concurrent.atomic.AtomicBoolean()
        val copyUntil=android.os.SystemClock.elapsedRealtime()+30000L
        val allowOne=selectedAction==ClipAction.SAVE_ONE && notice.files==1
        val channel=AtomicReference<LyraChannel?>()
        val scope=this
        val target=PeerLinks.states[g.id]?.target
        val pin=target?.let { PeerLinks.pinned(it) }
        val route=target?.let { PeerLinks.clipboardRoute(it) }
        if(target==null || pin==null || route==null || !TextSync.sameFileGrant(g,notice)){
            action=null;note="连接已变化，请重新选择设备";return@LaunchedEffect
        }
        val claim=QuickReceive.reserveClipboardPull()
        if(claim==null){
            action=null;note="正在使用其他传输通道，请在本次传输结束后再试";return@LaunchedEffect
        }
        // Keep the claim through worker cancellation and staged-file cleanup.
        coroutineContext.job.invokeOnCompletion { claim.close() }
        val completed=AtomicReference<List<TransferProof>>(emptyList())
        val worker=async(Dispatchers.IO){
            runCatching {
                runInterruptible {
                    val identity=computerIdentity(context,target,pin)
                    val signer=context.packageManager.getPackageInfo(context.packageName,
                        PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!.apkContentsSigners.first()
                    val digest=MessageDigest.getInstance("SHA-256").digest(signer.toByteArray())
                        .joinToString(""){"%02X".format(it.toInt() and 255)}
                    val file=ClipboardFile(seq)
                    val staged=mutableListOf<File>()
                    val hashes=mutableListOf<ByteArray>()
                    val payloadHash=MessageDigest.getInstance("SHA-256")
                    var completedBytes=0L
                    var total=0L
                    var lastUpdate=0L
                    var output:OutputStream?=null
                    var folder:File?=null
                    var phase=0
                    var manifest=emptyList<ClipboardFile.Info>()
                    val approved=java.util.concurrent.atomic.AtomicInteger(0)
                    val power=context.getSystemService(PowerManager::class.java)
                    val guard=context.getSystemService(KeyguardManager::class.java)
                    fun checkSession(){
                        check(!revoked.get()&&scope.isActive && route.live() && TextSync.sameFileGrant(g,notice) &&
                            (!paste||android.os.SystemClock.elapsedRealtime()<copyUntil) &&
                            transferUnlocked(power,guard))
                    }
                    val listener=object:LyraChannel.Listener{
                        override fun clipboardFiles()=true
                        override fun state(message:String){
                            if(message.contains("文件数据通道"))scope.launch{note=message}
                        }
                        override fun opened(){
                            checkSession()
                            channel.get()!!.send(file.requestInfo())
                            scope.launch {note="对端文件服务已连接，等待文件信息"}
                        }
                        override fun pollTransfer(){
                            checkSession()
                            if(phase!=1)return
                            val mask=approved.getAndSet(0)
                            if(mask!=0){
                                total=file.select(mask)
                                require(context.cacheDir.usableSpace>total*2+16777216L)
                                folder=Files.createTempDirectory(context.cacheDir.toPath(),"clip-").toFile()
                                checkSession()
                                channel.get()!!.send(file.fetch())
                                phase=2
                            }
                        }
                        override fun received(data:ByteArray){
                            checkSession()
                            val ch=channel.get()!!
                            if((phase==2||phase==4)&&file.consumeOptionalEnd(data))return
                            when(phase){
                                0->{
                                    val offer=file.readManifest(data,notice.files)
                                    manifest=offer
                                    phase=1
                                    if(paste){
                                        require(offer.size==1&&ClipImage.eligible(notice.imageCode,offer.single().size))
                                        checkSession()
                                        approved.set(1)
                                        scope.launch {note="正在接收本次复制的图片…"}
                                    }else if(allowOne && offer.size==1 && ClipboardFile.selectionBytes(offer,1)>=0){
                                        checkSession()
                                        approved.set(1)
                                        scope.launch {note="正在接收单个文件并校验…"}
                                    }else scope.launch {
                                        if(!scope.isActive||action!=selectedAction||!TextSync.sameFileGrant(g,notice))return@launch
                                        info=offer
                                        selection=if(offer.size==1&&offer.first().size<=ClipboardFile.LIMIT)1 else 0
                                        note="只下载勾选的文件，合计最多 512 MiB。"
                                        request={ mask ->
                                            if(scope.isActive&&action==selectedAction&&request!=null&&ClipboardFile.selectionBytes(offer,mask)>=0){
                                                request=null
                                                try{
                                                    checkSession()
                                                    approved.set(mask)
                                                    note="已确认 "+Integer.bitCount(mask)+" 个文件，等待传输"
                                                }catch(_:Exception){ch.close()}
                                            }
                                        }
                                    }
                                }
                                2->{
                                    val reply=file.acceptOffer(data)
                                    val item=manifest[file.index()]
                                    val f=File(checkNotNull(folder),item.name)
                                    require(f.createNewFile())
                                    staged.add(f)
                                    output=java.security.DigestOutputStream(f.outputStream().buffered(),payloadHash)
                                    phase=3
                                    ch.send(reply)
                                }
                                3->file.append(data,output!!)
                                else->error("unexpected file packet")
                            }
                            if(phase!=3)return
                            val now=android.os.SystemClock.elapsedRealtime()
                            if(now-lastUpdate>=250){
                                lastUpdate=now
                                val status="正在接收 "+staged.size+"/"+file.selectedCount()+
                                    " · "+(completedBytes+file.written())+" / "+total+" 字节"
                                scope.launch {note=status}
                            }
                            if(file.complete()){
                                output!!.close()
                                output=null
                                checkSession()
                                val expected=manifest[file.index()].size
                                require(staged.last().length()==expected)
                                hashes.add(payloadHash.digest())
                                completedBytes+=expected
                                if(staged.size<file.selectedCount()){
                                    // Receipt and next item are separate encrypted messages.
                                    val receipt=file.receipt()
                                    checkSession()
                                    ch.sendPair(receipt,file.fetch())
                                    phase=2
                                }else{
                                    check(staged.size==file.selectedCount() && completedBytes==total)
                                    if(paste){
                                        scope.launch {note="正在校验并准备图片…"}
                                        val png=PasteImageProvider.prepare(context,staged.single(),notice.imageCode,
                                            total,hashes.single()){checkSession()}
                                        prepared.set(png)
                                        if(revoked.get()||!scope.isActive)prepared.getAndSet(null)?.delete()
                                        checkSession()
                                    }else{
                                        scope.launch { note="正在回读并校验下载文件…" }
                                        val rows=ReceivedDownloads.publishChecked(context,staged,hashes){checkSession()}
                                        completed.set(rows.map { it.proof })
                                    }
                                    phase=4
                                    ch.closeGracefully(file.receipt())
                                }
                            }
                        }
                    }
                    val ch=LyraChannel(ClipboardFile.serviceFor(target.type),
                        LyraProtocol.channelUserInfo(context.packageName,digest),listener,
                        LyraAccountAuth(identity),identity.discoveryId,Build.MODEL)
                    channel.set(ch)
                    try{
                        checkSession()
                        ch.use {
                            if(target.type==2||target.type==1) it.runTabletFiles(g.channel) {
                                scope.isActive && route.live() && TextSync.sameFileGrant(g,notice)
                            } else it.run(target.address,target.port)
                        }
                    }
                    finally{
                        runCatching{output?.close()}
                        staged.forEach{it.delete()}
                        folder?.delete()
                    }
                }
            }
        }
        try{
            val result=withTimeoutOrNull(if(paste)30000L else 300000L){worker.await()}
            if(paste){
                val png=prepared.get()
                copied=png!=null&&result?.isSuccess==true&&runCatching {
                    PasteImageProvider.publish(context,png){
                        scope.isActive&&view.hasWindowFocus()&&view.isShown&&route.live()&&
                            android.os.SystemClock.elapsedRealtime()<copyUntil&&TextSync.sameFileGrant(g,notice)
                    }
                    PcTextSync.discardPending() // do not overwrite this tap with an older queued text
                    prepared.compareAndSet(png,null)
                }.getOrDefault(false)
                note=when {
                    copied -> "已复制到平板。请在 5 分钟内粘贴到支持图片的应用，未保存到下载目录。"
                    result==null -> "图片接收超时，未写入剪贴板。可改用文件接收。"
                    else -> "未复制。请保持此页可见，确认图片格式和大小，或改用文件接收。"
                }
                return@LaunchedEffect
            }
            proofs=completed.get()
            if(proofs.isEmpty())android.util.Log.i("MiClipFile","stage="+
                (if(info.isNotEmpty())"manifest" else "open")+" reason="+(result?.exceptionOrNull()?.javaClass?.simpleName?:"timeout"))
            val code=Regex("（(-?[0-9]{1,10})）").find(result?.exceptionOrNull()?.message.orEmpty())?.groupValues?.get(1)
            note=when{
                proofs.isNotEmpty()->"已保存 "+proofs.size+" 个文件到 Download，回读校验通过"
                result?.exceptionOrNull() is local.tabletshare.lyra.PendingBatch.PublicationUnknown ->
                    local.tabletshare.lyra.PendingBatch.PublicationUnknown.MESSAGE
                result?.exceptionOrNull() is ReceivedDownloads.SaveException -> "保存或校验失败，请检查可用空间并重试"
                result?.exceptionOrNull() is ClipboardFile.AmbiguousOffer -> "对端未能区分同名文件，请在对端分开复制"
                result?.exceptionOrNull() is IllegalArgumentException -> "文件信息无效或空间不足，未保存"
                result==null->"文件请求超时，请重新复制"
                code!=null->"对端未接受请求 · 状态 "+code
                else->"对端未提供可用文件或连接已关闭"
            }
        }finally{
            revoked.set(true)
            worker.cancel();channel.getAndSet(null)?.close()
            prepared.getAndSet(null)?.delete()
            request=null;action=null
        }
    }
    if(!running)AutoReceiveCard(inDialog=true)
    Text(note.ifBlank{g.note},style=MaterialTheme.typography.bodyMedium)
    TransferProofs(proofs,received=true)
    val bytes=ClipboardFile.selectionBytes(info,selection)
    val count=Integer.bitCount(selection)
    if(running && request!=null){
        val all=(1 shl info.size)-1
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text(when{
                count==0 -> "请选择文件"
                bytes<0 -> "已选文件超出 512 MiB，请减少选择"
                else -> "已选 "+count+"/"+info.size+" · "+bytes+" 字节"
            },Modifier.weight(1f),color=deviceTextColor(),style=MaterialTheme.typography.titleSmall)
            if(info.size>1){
                if(ClipboardFile.selectionBytes(info,all)>=0 && selection!=all)
                    TextButton(onClick={selection=all}){Text("全选")}
                else TextButton(enabled=count>0,onClick={selection=0}){Text("清空")}
            }
        }
        info.forEachIndexed { i,entry ->
            val bit=1 shl i
            val checked=selection and bit!=0
            val enabled=entry.size<=ClipboardFile.LIMIT
            Row(Modifier.fillMaxWidth().heightIn(min=52.dp).toggleable(
                value=checked, enabled=enabled, role=Role.Checkbox,
                onValueChange={ yes -> selection=if(yes)selection or bit else selection and bit.inv() }
            ),verticalAlignment=Alignment.CenterVertically) {
                Checkbox(checked=checked,onCheckedChange=null,enabled=enabled,modifier=Modifier.padding(10.dp))
                Column(Modifier.weight(1f).padding(vertical=6.dp)){
                    val prefix=if(entry.collision)"第 "+(i+1)+" 项 · " else ""
                    Text(prefix+"\u2068"+entry.originalName+"\u2069",color=deviceTextColor(),style=MaterialTheme.typography.bodyMedium)
                    if(entry.name!=entry.originalName)
                        Text("重名，拟保存为 \u2068"+entry.name+"\u2069",style=MaterialTheme.typography.bodySmall,
                            color=MaterialTheme.colorScheme.primary)
                    Text(if(enabled)entry.size.toString()+" 字节" else "超过 512 MiB，不能通过剪贴板接收",
                        style=MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    if(notice!=null&&notice.imageCode>=0&&!running&&!saved&&!copied){
        Text("将覆盖平板剪贴板，不读取原内容。仅限单张静态图片，最大 32 MiB、约 840 万像素。",style=MaterialTheme.typography.bodySmall)
        Button(modifier=Modifier.fillMaxWidth(),onClick={start(ClipAction.IMAGE)}){Text("复制图片到平板")}
    }
    Column {
        if(seq>=0&&!running&&!saved){
            if(notice?.files==1)FilledTonalButton(onClick={start(ClipAction.SAVE_ONE)}){Text(if(notice.imageCode>=0)"保存原图到下载目录" else "直接接收 1 个文件")}
            TextButton(onClick={start(ClipAction.INSPECT)}){Text("查看文件信息")}
        }
        if(running&&request!=null)Button(enabled=bytes>=0,onClick={request?.invoke(selection)}){
            Text(if(count==0)"接收到下载目录" else "接收 "+count+" 个文件")
        }
        TextButton(onClick={TextSync.end(g.id)}) { Text("停止文件接收") }
    }
}
