// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.*
import android.content.*
import android.graphics.drawable.Icon
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.compose.runtime.*
import local.tabletshare.R
import kotlinx.coroutines.*
import local.tabletshare.lyra.CenterTileStatus
import local.tabletshare.ui.ActionRow

/** Only the system can bind to this service. Listening never initiates a
 * discovery or grants the clipboard, file receiver or input any access. */
class ConnectTile : TileService() {
    private var listener: Job? = null
    private var locked by mutableStateOf(true)
    private val lockChange = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            locked = intent.action == Intent.ACTION_SCREEN_OFF || isLocked
        }
    }
    override fun onTileAdded() {
        super.onTileAdded()
        TilePresence.record(this,true)
    }
    override fun onTileRemoved() {
        endListening()
        TilePresence.record(this,false)
        super.onTileRemoved()
    }
    private fun summary(): Pair<Boolean,String> {
        if (locked) return false to CenterTileStatus.subtitle(true,0,false,false,false,false)
        var live = 0
        var connecting = false
        var files = false
        var text = false
        for (state in PeerLinks.states.values) {
            val peer = state.target
            if (!state.online || PeerLinks.pinned(peer)==null) {
                if (state.active) connecting=true
                continue
            }
            val channel = TextSync.channels[peer.id] ?: continue
            if (channel.lanEndpoint()==null) continue
            live++
            if (PeerLinks.reminders[peer.id]?.channel === channel) files=true
            if (PcTextSync.current?.members?.get(peer.id)?.let { it.ready && it.channel===channel }==true) text=true
        }
        val saved=AutoLinks.automatic(this).isNotEmpty()
        return (live>0) to CenterTileStatus.subtitle(false,live,connecting,saved,files,text)
    }
    override fun onStartListening() {
        super.onStartListening()
        if (listener!=null) return
        TilePresence.record(this,true)
        locked=isLocked
        registerReceiver(lockChange,IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
        },Context.RECEIVER_NOT_EXPORTED)
        listener=CoroutineScope(Dispatchers.Main.immediate).launch {
            snapshotFlow { summary() }.collect { (online,description) ->
                val tile=qsTile ?: return@collect
                tile.label="跨端智联"
                tile.subtitle=description
                tile.contentDescription="跨端智联，点按打开设备中心"
                tile.stateDescription=description
                tile.state=if(online)Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                tile.updateTile()
            }
        }
    }
    private fun endListening() {
        val active=listener ?: return
        listener=null
        active.cancel()
        unregisterReceiver(lockChange)
    }
    override fun onStopListening() {
        endListening()
        super.onStopListening()
    }
    override fun onDestroy() {
        endListening()
        super.onDestroy()
    }
    override fun onClick() {
        super.onClick()
        val show=Runnable {
            startActivityAndCollapse(centerIntent(this,41,false))
        }
        if (isLocked) unlockAndRun(show) else show.run()
    }
}

/** Explicit private destinations; a system launch always selects a tab,
 * including a warm singleTop launch. Do not clear a transfer above Home. */
internal fun centerLaunch(context:Context,preferences:Boolean=false) =
    Intent(context,MainActivity::class.java)
        .putExtra("tab",if(preferences)2 else 0)
        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)

internal fun centerIntent(context:Context,request:Int,preferences:Boolean) =
    PendingIntent.getActivity(context,request,
        centerLaunch(context,preferences).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

/** SystemUI's long-press handler. No external extras or intents are forwarded. */
class TilePreferencesActivity : Activity() {
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        if (intent.action==TileService.ACTION_QS_TILE_PREFERENCES &&
            !getSystemService(KeyguardManager::class.java).isDeviceLocked) {
            startActivity(centerLaunch(this,true))
        }
        finish()
    }
}

// Presence is a UI hint only; the system always owns addition and removal.
private object TilePresence {
    private var revision by mutableIntStateOf(0)
    private fun prefs(c:Context)=c.getSharedPreferences("center_tile",Context.MODE_PRIVATE)
    fun added(c:Context):Boolean {
        revision
        return prefs(c).getBoolean("present",false)
    }
    fun record(c:Context,value:Boolean) {
        if (added(c)==value)return
        prefs(c).edit().putBoolean("present",value).apply()
        revision++
    }
}

@Composable internal fun TileSetting(activity:Activity) {
    val present=TilePresence.added(activity)
    var requesting by remember { mutableStateOf(false) }
    ActionRow(if(present)"已添加到控制中心" else "添加到控制中心",
        if(requesting)"等待系统确认…" else "跨端智联 · 点按打开设备中心，长按进入互联设置") {
        if (requesting) return@ActionRow
        if (present) {
            Toast.makeText(activity,"可在系统快捷设置中调整磁贴位置",Toast.LENGTH_SHORT).show()
            return@ActionRow
        }
        requesting=true
        runCatching {
            activity.getSystemService(StatusBarManager::class.java).requestAddTileService(
                ComponentName(activity,ConnectTile::class.java),"跨端智联",
                Icon.createWithResource(activity,R.drawable.ic_connect_tile),activity.mainExecutor
            ) { result ->
                requesting=false
                val added=result==StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ||
                    result==StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED
                if (added) TilePresence.record(activity,true)
                Toast.makeText(activity,if(added)"已添加到控制中心" else "未添加，可在快捷设置中编辑",Toast.LENGTH_SHORT).show()
            }
        }.onFailure {
            requesting=false
            Toast.makeText(activity,"请在系统快捷设置中添加跨端智联",Toast.LENGTH_SHORT).show()
        }
    }
}
