// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.KeyguardManager
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import local.tabletshare.lyra.LanDiscovery
import local.tabletshare.lyra.TabletDisplayLease

/** Observe the existing auto-connect policy. No scan, pairing, permission
 * prompt, network change or persistent launch flag is introduced here. */
@Composable
internal fun SavedPhoneRelay(id:String,binding:String,relay:(LanDiscovery.Target,String?)->Unit,dismiss:()->Unit){
    val context=LocalContext.current
    val peer=PeerLinks.states[id]?.takeIf{it.online && it.target.type==1}?.target
    val route=peer?.let{PeerLinks.shareRoute(it)}
    val eligible=AutoLinks.automatic(context)[id]==binding
    var since by remember { mutableStateOf<Long?>(null) }
    var seconds by remember { mutableIntStateOf(60) }
    val currentRelay by rememberUpdatedState(relay)
    fun enter(){
        val started=since
        since=null
        dismiss()
        if(peer!=null && route!=null && PeerLinks.shareRoute(peer)===route &&
            TabletDisplayLease.matchesSavedPhone(binding,AutoLinks.automatic(context)[id],
                PeerLinks.pinned(peer),route,if(started==null)0L else SystemClock.elapsedRealtime()-started)){
            currentRelay(peer,route.token())
        }else Toast.makeText(context,"手机连接已变化或等待已超时，请重新选择",Toast.LENGTH_SHORT).show()
    }
    fun cancel(){since=null;dismiss()}
    LifecycleResumeEffect(Unit){onPauseOrDispose{cancel()}}
    LaunchedEffect(eligible,route,since){
        if(!eligible){cancel();return@LaunchedEffect}
        val start=since ?: return@LaunchedEffect
        if(route!=null){enter();return@LaunchedEffect}
        while(since==start){
            val left=60000L-(SystemClock.elapsedRealtime()-start)
            if(left<=0){
                cancel()
                Toast.makeText(context,"手机尚未上线，本次等待已结束",Toast.LENGTH_SHORT).show()
                break
            }
            seconds=((left+999)/1000).toInt()
            delay(minOf(1000L,left))
        }
    }
    AlertDialog(
        onDismissRequest={cancel()},
        title={Text(if(route!=null)"手机已同步" else "等待手机上线")},
        text={Text(when{
            route!=null->"进入接力页后，选择要打开的应用。"
            since!=null->"还剩 ${seconds} 秒。请解锁手机，确认两端连接同一网络，并开启小米互联。离开此页会停止等待。"
            else->"请解锁手机，确认两端连接同一网络，并开启小米互联。可在此等待 60 秒，同步后自动进入接力页，选择应用后才请求画面。"
        })},
        confirmButton={
            if(since==null)Button(onClick={if(route!=null)enter() else since=SystemClock.elapsedRealtime()}){
                Text(if(route!=null)"进入接力" else "上线后进入")
            }
        },
        dismissButton={TextButton(onClick={cancel()}){Text(if(since==null)"取消" else "停止等待")}}
    )
}

/** The pending action is intentionally neither saved nor restored. A background
 * reconnect or another phone with the same discovery ID must not open CAST. */
@Composable
internal fun rememberPhoneRelayAction(
    devices:List<LanDiscovery.Target>, name:String, checked:Boolean, certified:Boolean,
    account:()->Unit, permission:()->Unit
):(LanDiscovery.Target,String?)->Unit {
    val context=LocalContext.current
    val power=remember(context){context.getSystemService(PowerManager::class.java)}
    val lock=remember(context){context.getSystemService(KeyguardManager::class.java)}
    var resumed by remember { mutableStateOf(false) }
    var choice by remember { mutableStateOf<LanDiscovery.Target?>(null) }
    var waiting by remember { mutableStateOf<LanDiscovery.Target?>(null) }
    val currentDevices by rememberUpdatedState(devices)
    fun clear(){choice=null;waiting=null}
    fun visible()=resumed && power?.isInteractive==true && lock?.isDeviceLocked==false
    fun tell(message:String){Toast.makeText(context,message,Toast.LENGTH_SHORT).show()}
    fun launch(peer:LanDiscovery.Target,token:String){
        clear()
        if(!visible())return
        if(peer.type!=1 || PeerLinks.selectedSendPeer(token)!==peer){
            tell("手机连接已变化，请重新选择");return
        }
        context.startActivity(Intent(context,PhoneRelayActivity::class.java).putExtra("phoneRoute",token))
    }
    LifecycleResumeEffect(Unit) {
        resumed=true
        onPauseOrDispose { resumed=false;clear() }
    }
    choice?.let { peer ->
        AlertDialog(
            onDismissRequest={clear()},
            title={Text("连接手机并接力？")},
            text={Text("将验证「${peer.name}」是否为同账号手机。验证通过后保留同步，打开接力页。选择应用后才请求画面。")},
            dismissButton={TextButton(onClick={clear()}){Text("取消")}},
            confirmButton={Button(onClick={
                if(choice===peer){
                    choice=null
                    when {
                        !visible()->Unit
                        !checked || !certified->account()
                        context.needsLan()->permission()
                        currentDevices.none{it===peer} || PeerLinks.states[peer.id]?.active==true ->
                            tell("附近设备已变化，请重新选择")
                        else->{
                            PeerLinks.open(context,peer,name)
                            waiting=peer
                        }
                    }
                }
            }){Text("验证并连接")}}
        )
    }
    waiting?.let { peer ->
        val view=PeerLinks.states[peer.id]
        val token=PeerLinks.shareRoute(peer)?.token()
        LaunchedEffect(peer){
            delay(35000)
            if(waiting===peer){clear();tell("等待超时，手机同步后可点应用接力")}
        }
        LaunchedEffect(peer,view?.target,view?.active,token,checked,certified){
            if(waiting!==peer)return@LaunchedEffect
            when {
                !visible() || !checked || !certified || context.needsLan()->clear()
                view?.target!==peer || !view.active->{
                    clear()
                    tell(if(view?.target===peer)view.message else "手机连接已变化，请重新选择")
                }
                token!=null->launch(peer,token)
            }
        }
        AlertDialog(
            onDismissRequest={clear()},
            title={Text("正在连接手机")},
            text={Text("请在手机上确认系统提示。退出等待后仍会尝试同步，但不会自动打开接力。")},
            confirmButton={TextButton(onClick={clear()}){Text("退出等待")}}
        )
    }
    return { peer,token ->
        if(visible() && peer.type==1 && choice==null && waiting==null){
            when {
                token!=null->launch(peer,token)
                !checked->tell("正在检查账号，请稍候")
                !certified->account()
                context.needsLan()->permission()
                else->choice=peer
            }
        }
    }
}
