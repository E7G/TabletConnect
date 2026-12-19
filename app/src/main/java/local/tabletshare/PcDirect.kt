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
import java.util.concurrent.atomic.AtomicBoolean

/** FAST by default. A foreground, one-use owner selection may instead request
 * standard group provisioning. Never change STA or remove a pre-existing group. */
internal class PcDirect(private val app: Context,
    private val choice: DirectUpgrade.OwnerChoice?,
    private val report:(String)->Unit,
    private val live: () -> Boolean) : DirectUpgrade.Join {
    companion object {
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
    private val closed=AtomicBoolean()
    @Volatile private var stoppedReason:String?=null
    @Volatile private var address:Inet4Address?=null
    @Volatile private var operatingChannel=0
    private var channel:WifiP2pManager.Channel?=null
    private var inFlight=false
    private var requested=false
    private var groupName:String?=null
    private var ownSearch=false
    private var searchPending=false
    private var searching=false
    // Register only while our own authenticated group command is pending.
    // Read-only callback; Android continues to enforce nearby Wi-Fi permission.
    private var watcher:AutoCloseable?=null
    private var creating=false
    @android.annotation.TargetApi(36)
    private fun watch(m:WifiP2pManager):AutoCloseable?{
        val listener=object:WifiP2pManager.WifiP2pListener{
            override fun onGroupCreating() {
                if(valid()&&(inFlight||requested))creating=true
            }
            override fun onGroupCreationFailed(reason:Int){
                if(valid()&&creating&&address==null){
                    fail("系统未能加入电脑的临时直连组（$reason）")
                }
            }
        }
        return runCatching{
            m.registerWifiP2pListener(app.mainExecutor,listener)
            AutoCloseable{m.unregisterWifiP2pListener(listener)}
        }.getOrNull()
    }
    private fun valid()=!closed.get() && stoppedReason==null && live() && permitted(app)
    private fun fail(reason:String) {
        if(stoppedReason==null)stoppedReason=reason
        Log.w("TabletDirect",reason)
    }
    private inline fun safe(block:()->Unit){
        if(!valid())return
        try { block() }catch(_:Exception){fail("system rejected direct request")}
    }
    override fun begin(offer:DirectUpgrade.Offer){
        main.post { safe {
            val m=manager ?: return@safe fail("no p2p manager")
            val c=m.initialize(app,main.looper){if(!closed.get())fail("p2p service disconnected")}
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
        }}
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
                        searchPending=false
                        ownSearch=true
                        if(!valid() || !searching || channel!==c)stopSearch(m,c) else checkPeers()
                        if(closed.get())release(c)
                    }
                    override fun onFailure(reason:Int){
                        searchPending=false
                        if(closed.get())release(c) else fail("系统无法查找直连组（$reason）")
                    }
                })
            }catch(e:Exception){searchPending=false;throw e}
        }}
    }
    private fun connect(m:WifiP2pManager,c:WifiP2pManager.Channel,offer:DirectUpgrade.Offer,config:WifiP2pConfig){
        if(!valid()||channel!==c||requested||inFlight)return
        groupName=offer.ssid
        if(Build.VERSION.SDK_INT>=36)watcher=watch(m)
        inFlight=true
        try{
            m.connect(c,config,object:WifiP2pManager.ActionListener{
                override fun onSuccess(){
                    inFlight=false
                    requested=true
                    if(closed.get())release(c) else observe(m,c,offer)
                }
                override fun onFailure(reason:Int){
                    inFlight=false
                    fail("系统未受理直连请求（$reason）")
                    if(closed.get())release(c)
                }
            })
        }catch(e:Exception){inFlight=false;throw e}
    }
    private fun ours(g:WifiP2pGroup)=!g.isGroupOwner && g.networkName==groupName &&
        (choice==null || choice.selected(g.owner?.deviceAddress))
    private fun observe(m:WifiP2pManager,c:WifiP2pManager.Channel,offer:DirectUpgrade.Offer){
        safe {
            m.requestGroupInfo(c){ group -> safe inspect@{
                if(group==null){
                    if(address!=null)return@inspect fail("group lost")
                }else{
                    if(!ours(group))return@inspect fail("临时组与邀请或指定电脑不符，未开始接收")
                    val iface=NetworkInterface.getByName(group.getInterface())
                    val ip=iface?.inetAddresses?.toList()?.filterIsInstance<Inet4Address>()
                        ?.singleOrNull { it.isSiteLocalAddress && it!=offer.owner }
                    if(address!=null && address!=ip)return@inspect fail("临时直连地址已变化")
                    if(ip!=null){
                        m.requestConnectionInfo(c){ info -> safe {
                            if(info.groupFormed && !info.isGroupOwner && info.groupOwnerAddress==offer.owner){
                                operatingChannel=ScanResult.convertFrequencyMhzToChannelIfSupported(group.frequency)
                                    .takeIf{it in 1..233} ?: 0
                                address=ip
                            }else if(info.groupFormed)fail("group owner mismatch")
                            else if(address!=null)fail("临时直连已断开")
                        }}
                    }
                }
                main.postDelayed({observe(m,c,offer)},if(address==null)350L else 1200L)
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
        if(closed.compareAndSet(false,true))main.post {
            watcher?.let { runCatching{it.close()} };watcher=null
            channel?.let{release(it)}
        }
    }
    private fun release(c:WifiP2pManager.Channel){
        val m=manager
        fun done(){
            if(channel===c){channel=null;runCatching{c.close()}}
        }
        // If the framework has not replied to our connect command, keep its
        // own callback alive so an accepted late request is still released.
        if(m!=null)stopSearch(m,c)
        if(inFlight||searchPending){main.postDelayed({if((inFlight||searchPending)&&channel===c)done()},10000);return}
        if(!requested || m==null || !permitted(app))return done()
        val end=object:WifiP2pManager.ActionListener{
            override fun onSuccess(){Log.i("TabletDirect","released");done()}
            override fun onFailure(reason:Int){Log.w("TabletDirect","release status $reason");done()}
        }
        main.postDelayed({done()},3000)
        runCatching{
            m.requestGroupInfo(c){ g ->
                if(channel!==c)return@requestGroupInfo
                runCatching {
                    when {
                        g==null && address==null -> m.cancelConnect(c,end)
                        g!=null&&ours(g) -> m.removeGroup(c,end)
                        else -> done()
                    }
                }.onFailure{done()}
            }
        }.onFailure{done()}
    }
}
