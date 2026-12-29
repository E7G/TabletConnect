// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.MacAddress
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.*
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import local.tabletshare.lyra.DirectUpgrade
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface

/** FAST by default. A foreground, one-use owner selection may instead request
 * standard group provisioning. Never change STA or remove a pre-existing group. */
internal class PcDirect(private val app: Context,
    private val choice: DirectUpgrade.OwnerChoice?,
    private val report:(String)->Unit,
    private val live: () -> Boolean) : DirectUpgrade.Join {
    companion object {
        private val radio=DirectUpgrade.Radio()
        const val permission = Manifest.permission.NEARBY_WIFI_DEVICES
        fun permitted(c: Context) = c.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED
        fun capabilities(c: Context): Int {
            if (!permitted(c) || !c.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)) return 0
            val wifi=c.getSystemService(WifiManager::class.java) ?: return 0
            if (!wifi.isWifiEnabled) return 0
            return DirectUpgrade.clientCapabilities(wifi.is5GHzBandSupported)
        }
    }
    private val main=Handler(Looper.getMainLooper())
    private val manager=app.getSystemService(WifiP2pManager::class.java)
    private val turn=radio.ticket()
    @Volatile private var stoppedReason:String?=null
    @Volatile private var address:Inet4Address?=null
    @Volatile private var operatingChannel=0
    private var channel:WifiP2pManager.Channel?=null
    private var inFlight=false
    private var requested=false
    private var groupName:String?=null
    private var invitedOwner:Inet4Address?=null
    private var ownSearch=false
    private var searchPending=false
    private var searching=false
    // Register only while our own authenticated group command is pending.
    // Read-only callback; Android continues to enforce nearby Wi-Fi permission.
    private var watcher:AutoCloseable?=null
    private var creating=false
    private var formationEnded=false
    // Main looper only. A group event is a wake-up, never a transport grant.
    // Both polling and the callback use the same live session checks.
    private var groupHint=false
    private var settling=0
    private var pendingRead:Any?=null
    private val inspectGroup=Runnable {
        val c=channel
        val m=manager
        if(m!=null && c!=null && requested && valid()) observe(m,c)
    }
    private fun scheduleCheck(delayMs:Long){
        main.removeCallbacks(inspectGroup)
        main.postDelayed(inspectGroup,delayMs)
    }
    @android.annotation.TargetApi(36)
    private fun watch(m:WifiP2pManager):AutoCloseable?{
        val listener=object:WifiP2pManager.WifiP2pListener{
            override fun onGroupCreating() {
                if(valid()&&(inFlight||requested))creating=true
            }
            override fun onGroupCreated(p2pInfo:WifiP2pInfo,p2pGroup:WifiP2pGroup){
                safe {
                    if(groupHint || address!=null || (!inFlight && !requested) ||
                        !ours(p2pGroup))return@safe
                    groupHint=true
                    Log.i("TabletDirect","GROUP_READY_HINT")
                    // A stale pre-formation reply must not overwrite newer
                    // owner/address evidence. onSuccess handles an early event.
                    if(requested){
                        pendingRead=null
                        scheduleCheck(0)
                    }
                }
            }
            override fun onGroupCreationFailed(reason:Int){
                if(valid()&&creating&&address==null){
                    formationEnded=true
                    fail("系统未能加入电脑的临时直连组（$reason）")
                }
            }
        }
        return runCatching{
            m.registerWifiP2pListener(app.mainExecutor,listener)
            AutoCloseable{m.unregisterWifiP2pListener(listener)}
        }.getOrNull()
    }
    private fun valid()=!turn.closed() && stoppedReason==null && live() && permitted(app)
    private fun fail(reason:String) {
        if(stoppedReason==null)stoppedReason=reason
        Log.w("TabletDirect",reason)
    }
    private inline fun safe(block:()->Unit){
        if(!valid())return
        try { block() }catch(_:Exception){fail("system rejected direct request")}
    }
    override fun begin(offer:DirectUpgrade.Offer){
        main.post { acquire(offer) }
    }
    private fun acquire(offer:DirectUpgrade.Offer){
        safe {
            // Only wait for our own teardown. Never queue behind a live user,
            // and re-check the authenticated session and permission on every turn.
            when(turn.claim(SystemClock.elapsedRealtime())){
                DirectUpgrade.Radio.Decision.WAIT -> {
                    main.postDelayed({ acquire(offer) },50)
                    return@safe
                }
                DirectUpgrade.Radio.Decision.BUSY -> return@safe fail("临时直连正在使用或尚未释放")
                DirectUpgrade.Radio.Decision.START -> Unit
                else -> return@safe
            }
            val m=manager ?: return@safe fail("no p2p manager")
            val c=m.initialize(app,main.looper){if(!turn.closed())fail("p2p service disconnected")}
                ?: return@safe fail("no p2p channel")
            channel=c
            m.requestGroupInfo(c) { group -> safe checkGroup@{
                if(group!=null)return@checkGroup fail("existing group retained")
                m.requestConnectionInfo(c) { info -> safe connect@{
                    if(info==null || info.groupFormed)return@connect fail("p2p busy")
                    if(choice==null){
                        connect(m,c,offer,WifiP2pConfig.Builder().setNetworkName(offer.ssid)
                            .setPassphrase(offer.passphrase).enablePersistentMode(false).build())
                    }else findOwner(m,c,offer,choice)
                }}
            }}
        }
    }
    private fun stopSearch(m:WifiP2pManager,c:WifiP2pManager.Channel){
        searching=false
        if(ownSearch){
            ownSearch=false
            runCatching{m.stopPeerDiscovery(c,null)}
        }
    }
    private fun findOwner(m:WifiP2pManager,c:WifiP2pManager.Channel,offer:DirectUpgrade.Offer,
                          pick:DirectUpgrade.OwnerChoice){
        report("正在查找指定电脑的临时直连组…")
        searching=true
        val end=SystemClock.elapsedRealtime()+8000L
        main.postDelayed({
            if(channel===c && searching && valid()){
                stopSearch(m,c)
                fail("未找到识别码对应的电脑直连组，未连接其他设备")
            }
        },8000)
        fun checkPeers(){
            if(!searching || channel!==c || SystemClock.elapsedRealtime()>=end)return
            safe {
                m.requestPeers(c){ list -> safe scan@{
                    if(!searching || channel!==c || SystemClock.elapsedRealtime()>=end)return@scan
                    val candidates=list.deviceList.filter { pick.matches(it.deviceAddress) }
                    if(candidates.size>1)return@scan fail("存在重复的直连识别码，已停止")
                    val peer=candidates.singleOrNull()
                    if(peer==null || !pick.select(peer.deviceAddress,peer.status==WifiP2pDevice.AVAILABLE,
                            peer.isGroupOwner,peer.wpsPbcSupported())){
                        main.postDelayed({checkPeers()},300)
                        return@scan
                    }
                    stopSearch(m,c)
                    // A second check after discovery prevents taking over a connection
                    // that was established while the foreground search was running.
                    m.requestGroupInfo(c){ g -> safe recheck@{
                        if(g!=null || channel!==c)return@recheck fail("已有直连组，已保留")
                        val config=WifiP2pConfig.Builder()
                            .setDeviceAddress(MacAddress.fromString(peer.deviceAddress))
                            .enablePersistentMode(false).build()
                        config.wps.setup=WpsInfo.PBC
                        config.groupOwnerIntent=0
                        report("已找到指定电脑，正在协商入组。如系统提示配对，请核对设备。")
                        connect(m,c,offer,config)
                    }}
                }}
            }
        }
        m.requestDiscoveryState(c){ state -> safe start@{
            if(!searching || channel!==c)return@start
            if(state==WifiP2pManager.WIFI_P2P_DISCOVERY_STARTED){
                checkPeers()
                return@start
            }
            searchPending=true
            try{
                m.discoverPeers(c,object:WifiP2pManager.ActionListener{
                    override fun onSuccess(){
                        if(channel!==c)return
                        searchPending=false
                        ownSearch=true
                        if(!valid() || !searching || channel!==c)stopSearch(m,c) else checkPeers()
                        if(turn.closed())release(c)
                    }
                    override fun onFailure(reason:Int){
                        searchPending=false
                        if(turn.closed())release(c) else fail("系统无法查找直连组（$reason）")
                    }
                })
            }catch(e:Exception){searchPending=false;throw e}
        }}
    }
    private fun connect(m:WifiP2pManager,c:WifiP2pManager.Channel,offer:DirectUpgrade.Offer,config:WifiP2pConfig){
        if(!valid()||channel!==c||requested||inFlight)return
        groupName=offer.ssid
        invitedOwner=offer.owner
        if(Build.VERSION.SDK_INT>=36)watcher=watch(m)
        inFlight=true
        try{
            m.connect(c,config,object:WifiP2pManager.ActionListener{
                override fun onSuccess(){
                    if(channel!==c)return
                    inFlight=false
                    requested=true
                    if(turn.closed())release(c) else observe(m,c)
                }
                override fun onFailure(reason:Int){
                    inFlight=false
                    fail("系统未受理直连请求（$reason）")
                    if(turn.closed())release(c)
                }
            })
        }catch(e:Exception){inFlight=false;throw e}
    }
    private fun ours(g:WifiP2pGroup)=!g.isGroupOwner && g.networkName==groupName &&
        (choice==null || choice.selected(g.owner?.deviceAddress))
    private fun observe(m:WifiP2pManager,c:WifiP2pManager.Channel){
        safe {
            val read=Any()
            pendingRead=read
            // If the framework loses a reply, recheck without ever retrying
            // connect(). Ignore both late and superseded callbacks.
            scheduleCheck(1500L)
            fun current()=pendingRead===read && channel===c
            fun next(matched:Boolean){
                pendingRead=null
                // Group creation may precede the interface address. Bound the
                // short checks to one burst, even on duplicate group events.
                val delay=when{
                    address!=null -> 1200L
                    (matched||groupHint)&&settling<3 -> 50L shl (settling++)
                    else -> 350L
                }
                scheduleCheck(delay)
            }
            m.requestGroupInfo(c){ group -> safe inspect@{
                if(!current())return@inspect
                if(group==null){
                    if(address!=null)return@inspect fail("group lost")
                    return@inspect next(false)
                }
                if(!ours(group))return@inspect fail("临时组与邀请或指定电脑不符，未开始接收")
                val iface=NetworkInterface.getByName(group.getInterface())
                val ip=iface?.inetAddresses?.toList()?.filterIsInstance<Inet4Address>()
                    ?.singleOrNull { it.isSiteLocalAddress && it!=invitedOwner }
                if(address!=null && address!=ip)return@inspect fail("临时直连地址已变化")
                if(ip==null)return@inspect next(true)
                m.requestConnectionInfo(c){ info -> safe verify@{
                    if(!current())return@verify
                    if(info.groupFormed && !info.isGroupOwner && invitedOwner!=null &&
                        info.groupOwnerAddress==invitedOwner){
                        operatingChannel=ScanResult.convertFrequencyMhzToChannelIfSupported(group.frequency)
                            .takeIf{it in 1..233} ?: 0
                        if(address==null)Log.i("TabletDirect",
                            if(groupHint)"GROUP_VERIFIED_AFTER_HINT" else "GROUP_VERIFIED_BY_POLL")
                        address=ip
                    }else if(info.groupFormed)return@verify fail("group owner mismatch")
                    else if(address!=null)return@verify fail("临时直连已断开")
                    next(true)
                }}
            }}
        }
    }
    override fun failure()=stoppedReason
    override fun groupChannel()=if(address!=null && valid())operatingChannel else 0
    override fun poll():Inet4Address? {
        if(!valid())throw IOException("直连已停止")
        return address
    }
    override fun close(){
        if(turn.close())main.post {
            pendingRead=null
            main.removeCallbacks(inspectGroup)
            watcher?.let { runCatching{it.close()} };watcher=null
            channel?.let{release(it)} ?: turn.finish()
        }
    }
    private fun release(c:WifiP2pManager.Channel){
        if(channel!==c)return
        val m=manager
        fun done(){
            if(channel===c){channel=null;runCatching{c.close()};turn.finish()}
        }
        // If the framework has not replied to our connect command, keep its
        // own callback alive so an accepted late request is still released.
        if(m!=null)stopSearch(m,c)
        if(inFlight||searchPending){main.postDelayed({if((inFlight||searchPending)&&channel===c)done()},10000);return}
        if(!turn.startRemoval())return
        if(!requested || m==null || !permitted(app))return done()
        // Android may report command success before the old group disappears.
        // Observe only: never issue a second removal, even on timeout.
        fun checkRemoved(){
            if(channel!==c)return
            if(!permitted(app))return done()
            runCatching {
                m.requestGroupInfo(c){g->
                    if(channel===c){
                        if(g==null || !ours(g))done()
                        else main.postDelayed({checkRemoved()},100)
                    }
                }
            }.onFailure{done()}
        }
        val end=object:WifiP2pManager.ActionListener{
            override fun onSuccess(){Log.i("TabletDirect","release accepted");checkRemoved()}
            override fun onFailure(reason:Int){Log.w("TabletDirect","release status $reason");done()}
        }
        // CANCEL_CONNECT and REMOVE_GROUP apply to different framework states.
        // A failed cancellation can mean our invitation just completed. Recheck
        // the owner and the current group once, never retry a removal.
        var removalSent=false
        fun removeIfOurs(g:WifiP2pGroup?){
            if(channel!==c || removalSent)return
            if(!permitted(app) || g==null || !ours(g))return done()
            removalSent=true
            m.removeGroup(c,end)
        }
        // A reused network name alone is not evidence that this is still
        // the group we joined. Check both owner and group on both exit paths.
        fun verifyForRemoval(){
            if(!permitted(app) || invitedOwner==null)return done()
            runCatching{
                m.requestConnectionInfo(c){info->
                    if(channel!==c || removalSent)return@requestConnectionInfo
                    if(!permitted(app) || info==null || !info.groupFormed ||
                        info.isGroupOwner || info.groupOwnerAddress!=invitedOwner){
                        done()
                    }else runCatching{
                        m.requestGroupInfo(c){g->runCatching{removeIfOurs(g)}.onFailure{done()}}
                    }.onFailure{done()}
                }
            }.onFailure{done()}
        }
        val cancel=object:WifiP2pManager.ActionListener{
            private var answered=false
            override fun onSuccess(){
                if(answered || channel!==c)return
                answered=true
                end.onSuccess()
            }
            override fun onFailure(reason:Int){
                if(answered || channel!==c)return
                answered=true
                verifyForRemoval()
            }
        }
        main.postDelayed({done()},3000)
        runCatching{
            m.requestGroupInfo(c){ g ->
                if(channel!==c)return@requestGroupInfo
                runCatching {
                    when {
                        !permitted(app) -> done()
                        // A terminal formation callback plus no group means
                        // there is no pending request of ours left to cancel.
                        g==null && formationEnded -> done()
                        g==null && address==null -> m.cancelConnect(c,cancel)
                        g!=null && ours(g) -> verifyForRemoval()
                        else -> done()
                    }
                }.onFailure{done()}
            }
        }.onFailure{done()}
    }
}
