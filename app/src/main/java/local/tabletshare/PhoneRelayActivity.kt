// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager.LayoutParams as Flags
import androidx.activity.ComponentActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import local.tabletshare.lyra.*

/** Only the explicitly selected, still authenticated phone.
 * Monitoring never asks for a screen or catalog. Only a selected card can
 * start a single application screen on this same session. */
class PhoneRelayActivity : ComponentActivity() {
    private val token by lazy {
        val id=intent.identifier
        if(id==null)intent.getStringExtra("phoneRoute") else PhoneRelayWatch.routeFor(id)
    }
    private val preset by lazy { intent.getStringExtra("phonePreset") }
    // Navigation only. Opening this view does not opt in to receiving notices.
    private val noticePage by lazy { preset==null&&intent.getBooleanExtra("showNotices",false) }
    private val presetName by lazy { preset?.let{PhoneAppEntries.presetName(this,it)} }
    private var owner:PhoneRelayOwner?=null
    private var offerWait by mutableStateOf(false)
    private val videoCapable by lazy { mediaAvailable(this) }
    @Volatile private var visibleHere=false
    private var initial=false
    private var session by mutableStateOf<DesktopSession?>(null)
    private var app by mutableStateOf<MirrorRelay.App?>(null)
    private var web by mutableStateOf<MirrorRelay.Offer?>(null)
    private var selected by mutableStateOf<MirrorRelay.App?>(null)
    private var status by mutableStateOf("点击连接，等待手机发送接力。")
    private var ready by mutableStateOf(false)
    private var width by mutableIntStateOf(1080)
    private var height by mutableIntStateOf(2340)
    private var last:MotionEvent?=null
    private var output:SurfaceView?=null
    private var alertsAvailable by mutableStateOf(false)
    private var alertsEnabled by mutableStateOf(false)
    private var preview by mutableStateOf(false)
    private var notices by mutableStateOf<List<PhoneNotices.Notice>>(emptyList())

    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.addFlags(Flags.FLAG_SECURE)
        initial=savedInstanceState==null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY==0
        setContentView(ComposeView(this).apply {
            setContent {
                MaterialTheme(colorScheme=if(isSystemInDarkTheme())darkColorScheme() else lightColorScheme()){
                    RelayPage()
                }
            }
        })
    }
    override fun onResume(){
        super.onResume()
        visibleHere=true
        if(initial){initial=false;connect(intent.identifier)}
    }
    override fun onPause(){
        if(session!=null)stop("已离开接力，点击重新连接")
        visibleHere=false
        super.onPause()
    }
    private fun stop(reason:String){
        val old=owner
        owner=null;offerWait=false
        alertsAvailable=false;alertsEnabled=false;preview=false;notices=emptyList()
        cancelTouch()
        session=null;app=null;web=null;selected=null;ready=false;output=null
        window.clearFlags(Flags.FLAG_KEEP_SCREEN_ON)
        status=reason
        old?.close()
    }
    private fun refresh(s:DesktopSession){
        if(session!==s||selected!=null)return
        if(preset!=null){
            val choice=s.relayApp()?:return
            if(choice.source!=preset||choice.reason!=0){
                stop("应用与所选快捷方式不符，请重新选择");return
            }
            status="正在打开手机上的 $presetName…"
            selected=choice
            return
        }
        alertsAvailable=s.canShowNotices()
        notices=if(alertsEnabled&&alertsAvailable)s.phoneNotices() else emptyList()
        val next=s.relayApp()
        val page=s.relayWeb()
        if((app!=null||web!=null)&&next==null&&page==null)status="接力已过期或撤回，等待手机更新"
        if(next!=null||page!=null)status="可继续使用 · 请核对来源"
        app=next;web=page
    }
    private fun connect(wake:String?=null){
        if(!visibleHere||session!=null)return
        if(preset!=null&&(presetName==null||!videoCapable||
              PhoneAppEntries.presetName(this,preset!!)!=presetName)){
            stop("应用快捷方式已变化或无法显示，请返回设备中心");return
        }
        val peer=PeerLinks.selectedSendPeer(token)?.takeIf{it.type==1}
        val route=peer?.let{PeerLinks.shareRoute(it)}
        val parent=peer?.let{TextSync.channels[it.id]}
        val pin=peer?.let{PeerLinks.pinned(it)}
        if(peer==null||parent==null||route==null||pin==null||route.token()!=token){
            stop("手机连接已变化，请返回设备中心重新选择");return
        }
        val wasWaiting=PhoneRelayWatch.active(token)
        val resumed=PhoneRelayWatch.claim(token,wake,if(wake==null)preset else null)
        if((wake!=null||wasWaiting)&&resumed==null){
            stop("后台等待已失效，请重新选择手机");return
        }
        val connection=resumed?.owner?:PhoneRelayOwner(applicationContext,peer,route,pin,parent,preset)
        val next=connection.session
        owner=connection
        val listener=object:DesktopSession.Listener{
            private fun post(block:()->Unit)=runOnUiThread{
                if(visibleHere&&session===next)block()
            }
            override fun status(text:String)=post{status=text}
            override fun relayChanged()=post{refresh(next)}
            override fun size(w:Int,h:Int)=post{
                if(w>0&&h>0){cancelTouch();width=w;height=h}
            }
            override fun ready()=post{
                if(output?.holder?.surface?.isValid!=true||!next.ready(next.mainScreen()))return@post
                ready=true
                window.addFlags(Flags.FLAG_KEEP_SCREEN_ON)
            }
            override fun ended(reason:String)=post{stop(reason)}
        }
        connection.page=listener
        session=next
        if(resumed!=null){
            alertsEnabled=resumed.counts;preview=false
            status="已回到接力页 · 等待手机更新"
            refresh(next)
        }else{
            status="正在验证手机接力通道…"
            next.start()
        }
    }
    private fun park(active:DesktopSession,counts:Boolean){
        offerWait=false
        val link=owner?:return
        if(!visibleHere||session!==active||selected!=null||!active.canShowNotices())return
        val problem=PhoneRelayWatch.park(this,link,counts)
        if(problem!=null){
            if(active.isClosed)stop(problem)
            else {
                alerts(active,false,false)
                android.widget.Toast.makeText(this,problem,android.widget.Toast.LENGTH_LONG).show()
            }
            return
        }
        // Transfer only the connection. Normal pause, back, lock and finish
        // never opt in or leave an Activity attached to a waiting session.
        owner=null
        stop("已转入后台等待")
        finish()
    }
    @Composable private fun WaitPrompt(active:DesktopSession){
        var counts by remember(active){mutableStateOf(false)}
        AlertDialog(
            onDismissRequest={offerWait=false},
            title={Text("后台等待接力 5 分钟？")},
            text={
                Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
                    Text("可切到其他应用。手机发来接力后，点通知回到本页，再选择要打开的内容。后台不请求手机画面。")
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text("同时提醒新手机通知",Modifier.weight(1f))
                        Switch(checked=counts,onCheckedChange={counts=it})
                    }
                    Text(if(counts)"清空现有预览。通知栏只显示数量，返回后可查看最近 1 分钟的应用名称，不显示正文。"
                         else "已有手机通知及预览将清空，后台不收集手机通知。",style=MaterialTheme.typography.bodySmall)
                    Text("锁屏、断连或点通知中的停止等待即结束。",style=MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton={Button(onClick={park(active,counts)}){Text("开始等待")}},
            dismissButton={TextButton(onClick={offerWait=false}){Text("取消")}}
        )
    }
    private fun browse(active:DesktopSession,item:MirrorRelay.Offer){
        if(!visibleHere||session!==active)return
        val url=active.takeWeb(item)
        if(url==null){refresh(active);return}
        stop("已结束网页接力")
        runCatching{
            startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        }.onFailure{status="没有可打开此网页的应用"}
    }
    private fun send(e:MotionEvent):Boolean{
        val view=output?:return false
        val active=session?:return false
        if(!ready||view.width<=0||view.height<=0||!visibleHere)return false
        val count=e.pointerCount
        val ids=IntArray(count){e.getPointerId(it)}
        val x=IntArray(count){LyraDesktopProtocol.mapCoordinate(e.getX(it),view.width,width)}
        val y=IntArray(count){LyraDesktopProtocol.mapCoordinate(e.getY(it),view.height,height)}
        return active.touch(e.action,ids,x,y,e.xPrecision*width/view.width,e.yPrecision*height/view.height)
    }
    private fun cancelTouch(){
        val event=last?:return
        last=null
        event.action=MotionEvent.ACTION_CANCEL
        try{send(event)}finally{event.recycle()}
    }
    private fun touch(event:MotionEvent):Boolean{
        if(!ready)return false
        val action=event.actionMasked
        if(action==MotionEvent.ACTION_DOWN)cancelTouch() else if(last==null)return true
        val sent=send(event)
        last?.recycle();last=null
        if(sent&&action!=MotionEvent.ACTION_CANCEL&&action!=MotionEvent.ACTION_UP)
            last=if(action==MotionEvent.ACTION_POINTER_UP)DesktopActivity.remainingTouches(event)
                else MotionEvent.obtainNoHistory(event)
        return true
    }
    @Composable private fun Display(active:DesktopSession,item:MirrorRelay.App){
        AndroidView(modifier=Modifier.aspectRatio(width.toFloat()/height),
            factory={ctx->SurfaceView(ctx).apply{
                setSecure(true)
                contentDescription="手机接力画面"
                val view=this
                var started=false
                setOnTouchListener{_,event->output===view&&touch(event)}
                holder.addCallback(object:SurfaceHolder.Callback{
                    override fun surfaceCreated(h:SurfaceHolder){
                        if(session!==active||selected!==item||!visibleHere)return
                        output=view
                        if(started)active.mainSurface(h.surface)
                        else if(active.continueApp(item,h.surface))started=true
                        else if(session===active&&preset!=null)stop("本次应用请求已失效，请重新打开")
                        else if(session===active){
                            output=null;selected=null
                            status="接力已更新，请重新选择"
                            refresh(active)
                        }
                    }
                    override fun surfaceChanged(h:SurfaceHolder,f:Int,w:Int,hg:Int){}
                    override fun surfaceDestroyed(h:SurfaceHolder){
                        if(output===view){
                            cancelTouch();output=null;ready=false
                            window.clearFlags(Flags.FLAG_KEEP_SCREEN_ON)
                            if(session===active)active.mainSurface(null)
                        }
                    }
                })
            }})
    }
    private fun alerts(active:DesktopSession,enabled:Boolean,details:Boolean){
        if(session!==active||!visibleHere)return
        notices=emptyList()
        alertsEnabled=active.configureNotices(enabled,details)
        preview=alertsEnabled&&details
    }
    @Composable private fun PhoneAlerts(active:DesktopSession){
        OutlinedCard(Modifier.fillMaxWidth()){
            Column(Modifier.padding(horizontal=16.dp,vertical=8.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("手机通知",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                    Switch(checked=alertsEnabled,onCheckedChange={alerts(active,it,false)})
                }
                Text("只接收手机在本次接力中推送的新通知，默认仅显示应用名。结束即清空，不读取通知历史。",style=MaterialTheme.typography.bodySmall)
                if(alertsEnabled){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text("预览后续通知的标题和正文",Modifier.weight(1f))
                        Switch(checked=preview,onCheckedChange={alerts(active,true,it)})
                    }
                    if(notices.isEmpty())Text("暂无新通知",color=MaterialTheme.colorScheme.onSurfaceVariant)
                    else{
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Text("最近 1 分钟 · ${notices.size} 条",Modifier.weight(1f))
                            TextButton(onClick={
                                if(visibleHere&&session===active){active.clearPhoneNotices();refresh(active)}
                            }){Text("仅清空平板")}
                        }
                        for(n in notices){
                            HorizontalDivider()
                            Column(Modifier.padding(vertical=8.dp)){
                                Row(verticalAlignment=Alignment.CenterVertically){
                                    Text(n.app,Modifier.weight(1f),maxLines=2,style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
                                    TextButton(onClick={
                                        if(visibleHere&&session===active){active.dismissPhoneNotice(n);refresh(active)}
                                    }){Text("仅在平板移除")}
                                }
                                if(preview&&n.title.isNotEmpty())Text(n.title,maxLines=2,style=MaterialTheme.typography.titleSmall)
                                Text(if(preview&&n.text.isNotEmpty())n.text else "收到一条通知",maxLines=3)
                            }
                        }
                    }
                }
            }
        }
    }
    @Composable private fun RelayPage(){
        val active=session
        val current=selected
        if(offerWait&&active!=null&&current==null)WaitPrompt(active)
        val peer=PeerLinks.selectedSendPeer(token)?.takeIf{it.type==1}
        LaunchedEffect(active,current){
            if(active!=null&&current==null)while(session===active){delay(500);refresh(active)}
        }
        Surface(modifier=Modifier.fillMaxSize()){
            Column(Modifier.safeDrawingPadding().padding(horizontal=20.dp,vertical=8.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    TextButton(onClick={stop("已退出接力");finish()}){Text("返回")}
                    Text(presetName?:if(noticePage)"手机通知" else "应用接力",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f),maxLines=1)
                    if(active!=null&&current==null&&alertsAvailable)
                        TextButton(onClick={offerWait=true}){Text("后台等待")}
                    if(active!=null)TextButton(onClick={stop("接力已停止")}){Text("停止")}
                }
                Text(status,color=MaterialTheme.colorScheme.onSurfaceVariant)
                Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                    if(active!=null&&current!=null){
                        key(active,current){Display(active,current)}
                        if(!ready)CircularProgressIndicator()
                    }else Column(Modifier.widthIn(max=480.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement=Arrangement.spacedBy(12.dp)){
                        Text(peer?.name?:"手机已离线",style=MaterialTheme.typography.titleMedium)
                        if(active==null){
                            Button(enabled=peer!=null,onClick={connect()}){Text(if(preset==null)"重新连接" else "重新打开应用")}
                            if(peer!=null&&videoCapable)OutlinedButton(onClick={
                                if(PeerLinks.selectedSendPeer(token)===peer){
                                    startActivity(Intent(this@PhoneRelayActivity,DesktopActivity::class.java)
                                        .putExtra("phoneRoute",token))
                                }
                            }){Text("改用妙享桌面（整个屏幕）")}
                        }else if(preset!=null){
                            CircularProgressIndicator()
                            Text("仅请求此应用，不打开整个手机桌面。")
                        }else{
                            val item=app
                            val page=web
                            if(noticePage){
                                Text("需手机支持接力通知。前台等待 2 分钟；后台等待最多 5 分钟，仅提示条数。锁屏或断连即停止。")
                                if(alertsAvailable)PhoneAlerts(active)
                            }else if(item==null&&page==null){
                                Text("请先离开手机上的小米互联设置，打开要继续使用的应用。")
                                Text("手机发来可接力的应用后，卡片会出现在这里。无需在手机上先找到平板。")
                                Text("本页等待 2 分钟，不读取应用列表。若要切走，请先点「后台等待」；直接离开或锁屏会停止。")
                            }
                            if(item!=null)Card(Modifier.fillMaxWidth()){
                                Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                                    Text(item.label?:if(item.reason==2)"手机桌面" else "手机发来的应用",
                                        style=MaterialTheme.typography.titleLarge)
                                    if(item.source!=null&&item.source!=item.label)Text(item.source)
                                    Text(when{
                                        !videoCapable->"此设备没有可用的视频解码器"
                                        item.reason==2->"手机请求共享整个桌面，接受后可查看和操作。"
                                        item.kind==2->"继续使用手机上的文档应用，文件不下载到平板。"
                                        else->"通过手机加密画面继续操作，进度由手机应用保留。"
                                    })
                                    Button(enabled=videoCapable,onClick={
                                        if(session===active&&active.relayApp()===item){
                                            alerts(active,false,false)
                                            selected=item;web=null;status="正在准备接力画面…"
                                        }else refresh(active)
                                    }){Text(if(item.reason==2)"接收手机桌面" else "接力此应用")}
                                }
                            }
                            if(page!=null)OutlinedCard(Modifier.fillMaxWidth()){
                                Column(Modifier.padding(18.dp)){
                                    Text("https://"+page.host,style=MaterialTheme.typography.titleMedium)
                                    Text("只传网页链接，不同步手机 Cookie")
                                    TextButton(onClick={browse(active,page)}){Text("在平板打开网页")}
                                }
                            }
                            if(!noticePage&&alertsAvailable)PhoneAlerts(active)
                        }
                    }
                }
                if(active!=null&&current!=null)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly){
                    TextButton(enabled=ready,onClick={cancelTouch();active.keyPair(active.mainScreen(),KeyEvent.KEYCODE_BACK,0)}){Text("手机返回")}
                    TextButton(onClick={stop("接力已结束")}){Text("结束接力")}
                }
            }
        }
    }
}
