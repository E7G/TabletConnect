// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.os.SystemClock
import android.os.Bundle
import android.content.Intent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalView
import local.tabletshare.ui.InterconnectivityTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import local.tabletshare.lyra.LanDiscovery
import local.tabletshare.lyra.PhoneTopic

private val quickApps=linkedMapOf("com.tencent.mm" to "微信","com.tencent.mobileqq" to "QQ")

@Composable private fun NoticeCount(row:PhoneNoticeWatch.Row){
    ListItem(headlineContent={Text(quickApps[row.app]?:row.app)},
        supportingContent={
            val n=if(row.count>=PhoneTopic.MAX_KEYS)"至少 ${row.count}" else row.count.toString()
            val u=if(row.updates>=999)"999+" else row.updates.toString()
            Text("新通知 $n 条 · 更新 $u 次")
        })
}

/** Opening the local summary never connects a display, subscribes or
 * replays a notification. Launch only a reviewed local preset, on demand. */
class PhoneNoticeActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val token=intent.identifier
        if(token==null||savedInstanceState!=null){finish();return}
        val first=PhoneNoticeWatch.detail(token)?:run{finish();return}
        setContent {
            InterconnectivityTheme {
                val view=LocalView.current
                DisposableEffect(view){
                    val old=view.filterTouchesWhenObscured
                    view.filterTouchesWhenObscured=true
                    onDispose{view.filterTouchesWhenObscured=old}
                }
                var panel by remember{mutableStateOf(first)}
                var pending by remember{mutableStateOf<String?>(null)}
                LaunchedEffect(token){
                    while(!isFinishing){
                        delay(1000)
                        val fresh=PhoneNoticeWatch.detail(token)
                        if(fresh==null||fresh.route!=first.route){finish();break}
                        panel=fresh
                    }
                }
                Surface(Modifier.fillMaxSize()){
                    Box(Modifier.safeDrawingPadding(),contentAlignment=Alignment.TopCenter){
                        Column(Modifier.widthIn(max=640.dp).fillMaxSize().padding(horizontal=20.dp)){
                            Row(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
                                Text("手机通知",Modifier.weight(1f),style=MaterialTheme.typography.headlineSmall)
                                TextButton(onClick={finish()}){Text("完成")}
                            }
                            val left=panel.remaining
                            val ttl=if(left==Long.MAX_VALUE)"本次亮屏" else "剩余 ${(left+59999)/60000} 分钟"
                            Text("$ttl · 仅计数，锁屏或断连即停止。",color=MaterialTheme.colorScheme.onSurfaceVariant)
                            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())){
                                for(row in panel.rows)key(row.app){
                                    NoticeCount(row)
                                    val label=remember(row.app){PhoneAppEntries.presetName(this@PhoneNoticeActivity,row.app)}
                                    if(label!=null&&row.count>0){
                                        if(pending==row.app){
                                            Text("将通过应用接力在平板上显示手机的「$label」，不直接打开具体消息。",style=MaterialTheme.typography.bodyMedium)
                                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                                                TextButton(onClick={pending=null}){Text("取消")}
                                                Button(onClick={
                                                    pending=null
                                                    openPreset(token,first.route,row.app,label)
                                                }){Text("确认打开")}
                                            }
                                        }else TextButton(onClick={pending=row.app}){Text("打开手机应用 · $label")}
                                    }
                                    HorizontalDivider()
                                }
                            }
                            OutlinedButton(modifier=Modifier.fillMaxWidth().padding(vertical=12.dp),onClick={
                                PhoneNoticeWatch.stopIf(token)
                                finish()
                            }){Text("停止本次提醒")}
                        }
                    }
                }
            }
        }
    }
    private fun openPreset(token:String,route:String,id:String,label:String){
        if(!hasWindowFocus()||isFinishing||!transferUnlocked())return
        val fresh=PhoneNoticeWatch.detail(token)
        if(fresh==null||fresh.route!=route||fresh.rows.none{it.app==id&&it.count>0}||
            PhoneAppEntries.presetName(this,id)!=label){
            Toast.makeText(this,"提醒或连接已变化，请重新选择",Toast.LENGTH_SHORT).show()
            finish();return
        }
        if(DesktopConnectionService.desktopBusy()||PhoneRelayWatch.waiting()){
            Toast.makeText(this,"请先结束当前妙享桌面或接力等待",Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(Intent(this,PhoneRelayActivity::class.java)
            .putExtra("phoneRoute",route).putExtra("phonePreset",id))
        finish()
    }
    override fun onPause(){
        super.onPause()
        if(!isFinishing)finish()
    }
}

/** Passive counting and an independently confirmed single-app subscription. */
@Composable internal fun PhoneNoticePanel(target:LanDiscovery.Target) {
    val context=LocalContext.current
    var visible by remember{mutableStateOf(false)}
    var updates by remember{mutableIntStateOf(0)}
    var queued by remember{mutableStateOf(false)}
    var pkg by remember(target){mutableStateOf("")}
    var custom by remember(target){mutableStateOf("")}
    var picked by remember(target){mutableStateOf<List<String>>(emptyList())}
    fun clearSelection(){pkg="";custom="";picked=emptyList()}
    var active by remember{mutableStateOf<PhoneTopic?>(null)}
    var seconds by remember{mutableIntStateOf(0)}
    var count by remember{mutableIntStateOf(0)}
    var status by remember{mutableStateOf("")}
    var confirm by remember(target){mutableStateOf<PhoneTopic.Action?>(null)}
    var result by remember(target){mutableStateOf(PhoneTopic.Status.IDLE)}
    fun available()=visible && context.transferUnlocked() &&
        target.type==1 && PeerLinks.shareRoute(target)!=null
    fun stop(){
        active?.let{PeerLinks.endNotices(it)}
        active=null;seconds=0;count=0;updates=0;queued=false;confirm=null;result=PhoneTopic.Status.IDLE
    }
    fun begin(selected:List<String>,passive:Boolean):PhoneTopic? {
        if(selected.isEmpty()||(!passive&&selected.size!=1))return null
        val ch=TextSync.channels[target.id]
        val peer=PeerLinks.pinned(target)
        if(ch==null||peer==null||!available()){
            status="请先解锁并同步手机"
            return null
        }
        val grant=try {
            if(passive)PhoneTopic.passive(ch,peer,selected,SystemClock.elapsedRealtime(),System.currentTimeMillis())
            else PhoneTopic(ch,peer,selected.single(),SystemClock.elapsedRealtime(),System.currentTimeMillis())
        }catch(_:IllegalArgumentException){
            status="请填写完整的应用包名"
            return null
        }
        if(!PeerLinks.phoneNotices.compareAndSet(null,grant)){
            grant.close()
            status="已有手机通知任务，请先停止"
            return null
        }
        pkg=if(passive)"" else selected.single()
        active=grant;seconds=120;status=""
        return grant
    }
    fun handoff(owner:PhoneTopic,untilLock:Boolean){
        if(active===owner && available() && PhoneNoticeWatch.start(context,target,owner,untilLock)){
            // The watch now owns this exact grant. Disposal only closes page-owned grants.
            active=null;stop();clearSelection();status=""
        }else{
            stop()
            status="无法转到通知栏，请检查手机连接和「手机通知计数」通知权限。"
        }
    }
    LifecycleResumeEffect(target){
        visible=true
        onPauseOrDispose {visible=false;stop();clearSelection();status=""}
    }
    LaunchedEffect(active){
        val grant=active?:return@LaunchedEffect
        val end=SystemClock.elapsedRealtime()+120000L
        while(active===grant){
            val now=SystemClock.elapsedRealtime()
            val left=grant.remaining(TextSync.channels[target.id],PeerLinks.pinned(target),now)
            if(!available()||PeerLinks.phoneNotices.get()!==grant||left==0L){
                stop()
                status=if(now>=end-1000L)"等待结束，已清空计数" else "手机连接或授权已变化，已停止"
                break
            }
            count=grant.count()
            updates=grant.updates()
            queued=grant.announced()
            result=grant.status(now)
            seconds=((left+999L)/1000L).toInt().coerceIn(0,120)
            delay(250)
        }
    }
    val watch=PhoneNoticeWatch.tokenFor(target)
    if(watch!=null){
        Text(PhoneNoticeWatch.summary(target).orEmpty(),style=MaterialTheme.typography.titleMedium)
        if(visible)for(row in PhoneNoticeWatch.breakdown(target,watch)){
            NoticeCount(row)
        }
        Text("锁屏、熄屏或断连即停止。停止计数不会退订。",style=MaterialTheme.typography.bodySmall)
        TextButton(onClick={PhoneNoticeWatch.stopIf(watch)}){Text("停止提醒")}
        return
    }
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        if(active==null){
            val selected=picked
            val valid=selected.isNotEmpty()&&custom.isEmpty()
            val canAdd=PhoneTopic.validApp(custom)&&custom !in picked&&picked.size<PhoneTopic.MAX_APPS
            Text("手机通知 · 已选 ${selected.size} / ${PhoneTopic.MAX_APPS}",style=MaterialTheme.typography.titleMedium)
            Text("可多选手机已开启转发的应用。只统计新通知和更新，不显示正文，不自动订阅。锁屏、熄屏或断连即清空。",
                style=MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                for((id,label) in quickApps){
                    val chosen=id in selected
                    FilterChip(selected=chosen,enabled=chosen||selected.size<PhoneTopic.MAX_APPS,
                        onClick={
                            if(custom==id)custom=""
                            picked=if(chosen)picked-id else picked+id
                            status=""
                        },label={Text(if(chosen)"✓ $label" else label)})
                }
            }
            for(id in picked.filterNot{quickApps.containsKey(it)}){
                Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                    Text(id,modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                    TextButton(onClick={picked=picked-id;if(custom==id)custom="";status=""}){Text("移除")}
                }
            }
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                OutlinedTextField(value=custom,onValueChange={if(it.length<=160){custom=it.trim();status=""}},
                    modifier=Modifier.weight(1f),singleLine=true,label={Text("其他应用包名（可选）")},
                    enabled=picked.size<PhoneTopic.MAX_APPS||custom.isNotEmpty(),
                    isError=custom.isNotEmpty()&&!PhoneTopic.validApp(custom))
                TextButton(enabled=canAdd,onClick={
                    picked=picked+custom;custom="";status=""
                }){Text("添加")}
            }
            if(custom.isNotEmpty())Text(when{
                custom in picked -> "已选择此应用，请清空输入框。"
                !PhoneTopic.validApp(custom) -> "请输入完整包名，例如 org.example.chat"
                canAdd -> "请先点「添加」，或清空输入框。"
                else -> "已达上限，请先移除一个应用。"
            },style=MaterialTheme.typography.bodySmall)
            if(status.isNotEmpty())Text(status)
            Button(enabled=valid&&visible,onClick={
                begin(selected,true)?.let{handoff(it,true)}
            }){Text(if(selected.size>1)"接收 ${selected.size} 个应用 · 本次亮屏" else "通知栏接收 · 本次亮屏")}
            if(selected.size<=1){
                OutlinedButton(enabled=valid&&visible,onClick={begin(selected,false)}){
                    Text("在此页等待 2 分钟及管理订阅")
                }
            }else Text("管理手机订阅时，请仅选择一个应用。",style=MaterialTheme.typography.bodySmall)
        }else{
            Text(if(count==0)"等待手机推送 · 剩余 ${seconds} 秒"
                else if(count>=64)"已收到至少 64 条 · 剩余 ${seconds} 秒"
                else "收到 ${count} 条新通知 · 剩余 ${seconds} 秒")
            if(updates>0)Text("已有通知更新 "+(if(updates==999)"999+" else updates.toString())+" 次")
            Text(pkg,style=MaterialTheme.typography.bodySmall)
            val pending=result==PhoneTopic.Status.QUEUED||result==PhoneTopic.Status.WAITING
            val note=when(result){
                PhoneTopic.Status.IDLE -> when {
                    count>0 -> "已收到所选应用的通知，重复送达不重复计数。"
                    !queued -> "正在准备通知通道…"
                    else -> "平板已准备接收，未收到该应用通知。可在下方申请订阅。"
                }
                PhoneTopic.Status.QUEUED -> "等待当前手机连接发送请求…"
                PhoneTopic.Status.WAITING -> "等待手机回报，请留意手机上的授权提示。"
                PhoneTopic.Status.SUBSCRIBED -> if(count>0)"手机回报已订阅，本次已收到通知。" else "手机回报已订阅，尚未收到通知。"
                PhoneTopic.Status.UNSUBSCRIBED -> "手机回报已取消订阅。"
                PhoneTopic.Status.SWITCH_OFF -> "手机的跨设备通知开关已关闭，请在手机核对订阅。"
                PhoneTopic.Status.PERMISSION -> "手机尚未授权，请在手机确认后再操作。"
                PhoneTopic.Status.MISSING -> "手机回报未安装该应用，请核对包名。"
                PhoneTopic.Status.DECLINED -> "手机未确认操作成功，请在手机核对订阅。"
                PhoneTopic.Status.NOT_SENT -> "请求未发出，请检查连接。"
                PhoneTopic.Status.UNKNOWN -> "未收到回报，订阅状态未知。请在手机核对。"
            }
            Text(note,style=MaterialTheme.typography.bodySmall)
            Text("离开此页默认停止。转到通知栏后，锁屏、熄屏、断连或点停止即清空。停止不会退订。",
                style=MaterialTheme.typography.bodySmall)
            if(status.isNotEmpty())Text(status,style=MaterialTheme.typography.bodySmall)
            OutlinedButton(enabled=visible&&!pending&&confirm==null,onClick={
                active?.let{handoff(it,true)}
            }){Text("转到通知栏 · 本次亮屏")}
            TextButton(enabled=visible&&!pending&&confirm==null,onClick={
                active?.let{handoff(it,false)}
            }){Text("转到通知栏 · 仅 15 分钟")}
            if(seconds>20){
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedButton(enabled=!pending,onClick={confirm=PhoneTopic.Action.SUBSCRIBE}){Text("申请订阅")}
                    OutlinedButton(enabled=!pending,onClick={confirm=PhoneTopic.Action.UNSUBSCRIBE}){Text("取消订阅")}
                }
            }else if(!pending)Text("如需管理订阅，请重新开始等待。",style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={stop();status="计数已清空，手机订阅不受影响"}){Text("停止等待")}
            val grant=active
            val action=confirm
            if(grant!=null&&action!=null){
                val add=action==PhoneTopic.Action.SUBSCRIBE
                val verb=if(add)"申请订阅" else "取消订阅"
                AlertDialog(onDismissRequest={confirm=null},title={Text("向这台手机发出「$verb」请求？")},
                    text={Text("仅发送应用包名：$pkg\n\n"+if(add)
                        "手机可能请求系统授权，并持续向本平板发送该应用的通知（可能含正文）。本页只计数。结束等待不会退订，需要时请单独取消订阅。"
                        else "这会请求手机停止向本平板转发该应用的通知，包括以前已订阅的同一应用。")},
                    dismissButton={TextButton(onClick={confirm=null}){Text("返回")}},
                    confirmButton={Button(onClick={
                        confirm=null
                        val now=SystemClock.elapsedRealtime()
                        if(active!==grant||PeerLinks.phoneNotices.get()!==grant||!available()||
                            !grant.confirm(TextSync.channels[target.id],PeerLinks.pinned(target),action,now)){
                            stop();status="连接或等待时间已变化，未发送请求。"
                        }else result=grant.status(now)
                    }){Text("确认$verb")}})
            }
        }
    }
}
