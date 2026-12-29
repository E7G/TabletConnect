// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.*
import android.content.*
import android.media.*
import local.tabletshare.lyra.LocateTone
import local.tabletshare.lyra.LocateTone.End
import android.os.*
import androidx.compose.runtime.*
import local.tabletshare.lyra.CenterChannel
import local.tabletshare.lyra.LocateDispatch
import java.util.function.BooleanSupplier

/** Main thread owns playback. No screen wake, DND bypass or system-volume changes. */
internal object FindPad {
    private const val CHANNEL="tabletshare.locate"
    private const val NOTE=1654
    private const val FAILURE=1655
    const val STOP="local.tabletshare.LOCATE_STOP."
    private val main=Handler(Looper.getMainLooper())
    // finish() cancels only the current tone's timers. Clearing the dispatch
    // handler used to silently discard queued STATUS/STOP FutureTasks.
    private val timers=Handler(Looper.getMainLooper())
    private var track:AudioTrack?=null
    private var focus:AudioFocusRequest?=null
    private var sound:AudioManager?=null
    private var session:Any?=null
    // The transport polls this snapshot only while its own locate is active.
    // AudioTrack and all playback mutations stay on the main thread.
    @Volatile private var sounding:Any?=null
    fun soundingFor(owner:Any)=sounding===owner
    private var manager:NotificationManager?=null
    private var stopAction:String?=null
    private var playbackService:PeerLinkService?=null
    @Volatile private var lastStart=-1L
    fun cooldownSeconds()=LocateTone.cooldownSeconds(lastStart,SystemClock.elapsedRealtime())
    var playing by mutableStateOf(false)
        private set
    fun available(c:Context):Boolean {
        val nm=c.getSystemService(NotificationManager::class.java)
        // Create the channel before checking it.  The old order checked a
        // missing channel and then rejected the first background request on
        // some Android 14 builds.  createNotificationChannel is idempotent.
        if(Build.VERSION.SDK_INT>=26 && nm.getNotificationChannel(CHANNEL)==null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL,"响铃查找",NotificationManager.IMPORTANCE_LOW))
        val permission = Build.VERSION.SDK_INT < 33 ||
            c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        return permission && nm.areNotificationsEnabled() &&
            (nm.getNotificationChannel(CHANNEL)?.importance ?: NotificationManager.IMPORTANCE_LOW) !=
                NotificationManager.IMPORTANCE_NONE
    }
    fun stopIf(action:String?){if(action!=null&&action==stopAction)finish(End.NOTIFICATION)}
    fun clearFailure(c:Context){
        runCatching{c.getSystemService(NotificationManager::class.java).cancel(FAILURE)}
    }
    private fun failed(c:Context,reason:String){
        // Silent and local. Tapping opens the app to restore the link from
        // a visible Activity, never starts playback or grants permission.
        runCatching {
            if(!available(c))return@runCatching
            val note=Notification.Builder(c,CHANNEL).setSmallIcon(R.drawable.ic_connect_tile)
                .setContentTitle("本次查找未能响铃").setContentText(reason)
                .setStyle(Notification.BigTextStyle().bigText(reason))
                .setContentIntent(centerIntent(c,FAILURE,false)).setAutoCancel(true)
                .setOnlyAlertOnce(true).setGroup("locate_status")
                .setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY).setTimeoutAfter(300000)
                .setVisibility(Notification.VISIBILITY_PRIVATE).build()
            c.getSystemService(NotificationManager::class.java).notify(FAILURE,note)
        }
    }
    private var tone:LocateTone.Playback?=null
    fun release(owner:Any){if(session===owner)finish(End.RELEASE)}
    fun stop(){finish(End.BUTTON)}
    fun shutdown(){finish(End.RELEASE)}
    private fun finish(reason:End){
        check(Looper.myLooper()==Looper.getMainLooper())
        if(playing){
            android.util.Log.i("TabletCenter","LOCATE_END_"+reason.name)
            android.util.Log.i("TabletCenter","LOCATE_STOPPED")
        }
        tone?.finish(reason)
        tone=null
        sounding=null;stopAction=null;session=null;playing=false
        timers.removeCallbacksAndMessages(null)
        runCatching{track?.stop()}
        runCatching{track?.release()};track=null
        focus?.let { runCatching{sound?.abandonAudioFocusRequest(it)} }
        focus=null;sound=null
        runCatching{manager?.cancel(NOTE)};manager=null
        val service=playbackService
        playbackService=null
        runCatching{service?.locateMode(false)}.onFailure{
            android.util.Log.w("TabletCenter","LOCATE_MODE_RELEASE_FAILED")
        }
    }
    private fun start(c:PeerLinkService,owner:Any,alarmGrant:()->Boolean,authorized:()->Boolean,
                      timely:BooleanSupplier):Int {
        if(session===owner)return 0
        val now=SystemClock.elapsedRealtime()
        if(session!=null||LocateTone.cooldownSeconds(lastStart,now)>0||!available(c))return CenterChannel.DENIED
        val audio=c.getSystemService(AudioManager::class.java)
        val alarm=alarmGrant()
        val stream=if(alarm)AudioManager.STREAM_ALARM else AudioManager.STREAM_NOTIFICATION
        val nm=c.getSystemService(NotificationManager::class.java)
        fun permitted():Boolean {
            val mode=audio.ringerMode
            return LocateTone.audible(authorized()&&alarm==alarmGrant()&&available(c),alarm,
                audio.mode==AudioManager.MODE_NORMAL,
                nm.currentInterruptionFilter==NotificationManager.INTERRUPTION_FILTER_ALL,
                mode==AudioManager.RINGER_MODE_NORMAL,mode==AudioManager.RINGER_MODE_VIBRATE,
                !audio.isStreamMute(stream)&&audio.getStreamVolume(stream)>0,SystemClock.elapsedRealtime()-now)
        }
        if(!permitted()){
            android.util.Log.i("TabletCenter","LOCATE_AUDIO_BLOCKED")
            if(authorized())failed(c,"请检查勿扰、通话状态、振动响铃许可和对应音量。")
            return CenterChannel.DENIED
        }
        return try{
            if(!available(c)||!authorized())return CenterChannel.DENIED
            val action=STOP+java.util.UUID.randomUUID()
            val exit=PendingIntent.getService(c,NOTE,Intent(c,PeerLinkService::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            val note=Notification.Builder(c,CHANNEL).setSmallIcon(R.drawable.ic_connect_tile)
                .setContentTitle("正在查找此平板").setContentText("点按停止响铃 · 最长 20 秒")
                .setWhen(System.currentTimeMillis()+LocateTone.LIMIT)
                .setUsesChronometer(true).setChronometerCountDown(true)
                .setOngoing(true).setContentIntent(exit).setTimeoutAfter(21000)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(Notification.Action.Builder(null,"停止响铃",exit).build()).build()
            clearFailure(c)
            manager=nm;stopAction=action;session=owner
            try{
                c.locateMode(true)
                playbackService=c
            }catch(_:RuntimeException){
                android.util.Log.i("TabletCenter","LOCATE_MODE_DENIED")
                finish(End.ERROR)
                failed(c,"系统未允许后台播放。请点按打开跨端智联，回到桌面后再发起查找。")
                return CenterChannel.DENIED
            }
            nm.notify(NOTE,note)
            val attrs=AudioAttributes.Builder()
                .setUsage(if(alarm)AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            val request=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs).setOnAudioFocusChangeListener({change->
                    if(change<0&&stopAction==action)finish(End.FOCUS)
                },main).build()
            if(audio.requestAudioFocus(request)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED){
                android.util.Log.i("TabletCenter","LOCATE_FOCUS_DENIED")
                finish(End.ERROR)
                failed(c,"未取得音频焦点。请点按打开跨端智联，确认没有通话后回到桌面，再发起查找。")
                return CenterChannel.DENIED
            }
            sound=audio;focus=request
            android.util.Log.i("TabletCenter","LOCATE_FOCUS_GRANTED")
            val samples=LocateTone.samples()
            val player=AudioTrack.Builder().setAudioAttributes(attrs)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(LocateTone.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size*2).build()
            track=player
            val speaker=audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull{
                it.type==AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            }?:error("无内置扬声器")
            check(player.setPreferredDevice(speaker))
            check(player.write(samples,0,samples.size)==samples.size)
            check(player.setLoopPoints(0,samples.size,9)==AudioTrack.SUCCESS)
            check(player.setVolume(LocateTone.gain(0))==AudioTrack.SUCCESS&&permitted())
            if(!timely.asBoolean){
                finish(End.RELEASE)
                return CenterChannel.DENIED
            }
            player.play()
            fun pulse(){
                if(session!==owner||stopAction!=action)return
                val allowed=runCatching{
                    val route=player.routedDevice
                    permitted()&&player.playState==AudioTrack.PLAYSTATE_PLAYING&&
                       (route==null||route.type==AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)&&
                       player.setVolume(LocateTone.gain(SystemClock.elapsedRealtime()-now))==AudioTrack.SUCCESS
                }.getOrDefault(false)
                if(!allowed){
                    finish(if(SystemClock.elapsedRealtime()-now>=LocateTone.LIMIT)End.TIMEOUT else End.POLICY)
                    return
                }
                timers.postDelayed({pulse()},500L)
            }
            pulse()
            if(session!==owner)return CenterChannel.DENIED
            val record=LocateTone.Playback()
            tone=record
            check(LocateDispatch.timeout(timers,now,record,{tone}){finish(End.TIMEOUT)})
            lastStart=now;playing=true;sounding=owner
            android.util.Log.i("TabletCenter","LOCATE_STARTED")
            0
        }catch(_:Exception){
            android.util.Log.i("TabletCenter","LOCATE_PLAYER_ERROR")
            finish(End.ERROR)
            failed(c,"无法使用内置扬声器，请检查平板的音频输出后重试。")
            CenterChannel.DENIED
        }
    }
    fun handle(c:PeerLinkService,owner:Any,method:Int,alarmGrant:()->Boolean,
               accepted:(LocateTone.Playback)->Unit,allowed:()->Boolean):Int {
        // Allow a cold main-thread dispatch, still bounded by the PC deadline.
        val arrival=SystemClock.elapsedRealtime()
        // The phone can flush a burst of queued STARTs on reconnect.
        // Reject during cooldown before posting; don't turn a delayed
        // dispatch into a new ring. STOP and STATUS always reach main.
        if(LocateTone.rejectEarly(method,sounding===owner,lastStart,arrival))
            return CenterChannel.DENIED
        return LocateDispatch.run(main,method,arrival,{allowed()},{tone},{timely->
            when(method){
                CenterChannel.START -> start(c,owner,alarmGrant,allowed,timely)
                CenterChannel.STOP -> {if(session===owner)finish(End.REMOTE);0}
                CenterChannel.STATUS -> if(session===owner)CenterChannel.RINGING else CenterChannel.IDLE
                else -> CenterChannel.DENIED
            }
        },{accepted(it)},{release(owner)})
    }
}
