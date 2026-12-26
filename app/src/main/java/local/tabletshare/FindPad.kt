// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.*
import android.content.*
import android.media.*
import local.tabletshare.lyra.LocateTone
import android.os.*
import androidx.compose.runtime.*
import local.tabletshare.lyra.CenterChannel
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Main thread owns playback. No screen wake, DND bypass or system-volume changes. */
internal object FindPad {
    private const val CHANNEL="tabletshare.locate"
    private const val NOTE=1654
    const val STOP="local.tabletshare.LOCATE_STOP."
    private val main=Handler(Looper.getMainLooper())
    private var track:AudioTrack?=null
    private var focus:AudioFocusRequest?=null
    private var sound:AudioManager?=null
    private var session:Any?=null
    private var manager:NotificationManager?=null
    private var stopAction:String?=null
    private var lastStart=-60000L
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
    fun stopIf(action:String?){if(action!=null&&action==stopAction)stop()}
    fun release(owner:Any){if(session===owner)stop()}
    fun stop(){
        check(Looper.myLooper()==Looper.getMainLooper())
        if(playing)android.util.Log.i("TabletCenter","LOCATE_STOPPED")
        stopAction=null;session=null;playing=false
        main.removeCallbacksAndMessages(null)
        runCatching{track?.stop()}
        runCatching{track?.release()};track=null
        focus?.let { runCatching{sound?.abandonAudioFocusRequest(it)} }
        focus=null;sound=null
        runCatching{manager?.cancel(NOTE)};manager=null
    }
    private fun start(c:Context,owner:Any,alarmGrant:()->Boolean,authorized:()->Boolean):Int {
        if(session===owner)return 0
        val now=SystemClock.elapsedRealtime()
        if(session!=null||now-lastStart<30000L||!available(c))return CenterChannel.DENIED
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
            return CenterChannel.DENIED
        }
        return try{
            if(!available(c)||!authorized())return CenterChannel.DENIED
            val action=STOP+java.util.UUID.randomUUID()
            val exit=PendingIntent.getService(c,NOTE,Intent(c,PeerLinkService::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            val note=Notification.Builder(c,CHANNEL).setSmallIcon(R.drawable.ic_connect_tile)
                .setContentTitle("正在查找此平板").setContentText("点按停止响铃 · 最长 20 秒")
                .setOngoing(true).setContentIntent(exit).setTimeoutAfter(21000)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(Notification.Action.Builder(null,"停止响铃",exit).build()).build()
            manager=nm;stopAction=action;session=owner
            nm.notify(NOTE,note)
            val attrs=AudioAttributes.Builder()
                .setUsage(if(alarm)AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            val request=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs).setOnAudioFocusChangeListener({change->
                    if(change<0&&stopAction==action)stop()
                },main).build()
            sound=audio;focus=request
            check(audio.requestAudioFocus(request)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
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
                    stop();return
                }
                main.postDelayed({pulse()},500L)
            }
            pulse()
            if(session!==owner)return CenterChannel.DENIED
            main.postAtTime({if(stopAction==action)stop()},SystemClock.uptimeMillis()+
                (LocateTone.LIMIT-(SystemClock.elapsedRealtime()-now)).coerceAtLeast(0L))
            lastStart=now;playing=true
            android.util.Log.i("TabletCenter","LOCATE_STARTED")
            0
        }catch(_:Exception){android.util.Log.i("TabletCenter","LOCATE_PLAYER_ERROR");stop();CenterChannel.DENIED}
    }
    fun handle(c:Context,owner:Any,method:Int,alarmGrant:()->Boolean,allowed:()->Boolean):Int {
        // Allow a cold main-thread dispatch, still bounded by the PC deadline.
        val end=SystemClock.elapsedRealtime()+1800
        val task=FutureTask<Int>{
            if(!allowed()||SystemClock.elapsedRealtime()>end)CenterChannel.DENIED
            else when(method){
                CenterChannel.START -> start(c,owner,alarmGrant,allowed)
                CenterChannel.STOP -> {release(owner);0}
                CenterChannel.STATUS -> if(session===owner)CenterChannel.RINGING else CenterChannel.IDLE
                else -> CenterChannel.DENIED
            }
        }
        main.post(task)
        return try{task.get(2200,TimeUnit.MILLISECONDS)}catch(_:Exception){
            android.util.Log.i("TabletCenter","LOCATE_DISPATCH_END")
            task.cancel(false)
            if(method==CenterChannel.START)main.post{release(owner)}
            CenterChannel.DENIED
        }
    }
}
