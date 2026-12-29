// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.app.KeyguardManager
import android.graphics.Color
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.*
import android.widget.*
import local.tabletshare.*
import java.net.InetAddress

/** One foreground display for one currently verified PC. No remote input or recording. */
class PcDisplayActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var root: FrameLayout
    private lateinit var video: SurfaceView
    private lateinit var label: TextView
    private lateinit var cover: View
    private lateinit var start: Button
    private lateinit var exit: Button
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val guard by lazy { getSystemService(KeyguardManager::class.java) }
    private val token by lazy { intent.getStringExtra("route") }
    private val automatic by lazy { intent.getStringExtra("projection_visit") }
    private var visit:PcDisplayVisit?=null
    private var stream: WfdReceiver? = null
    private var wifiLock:WifiManager.WifiLock?=null
    // No network changes. Never hold while waiting, in background, or
    // after this authenticated display session is released.
    private fun requestLatency(){
        if(wifiLock!=null||!visible||stream==null||owner?.active()!=true)return
        try{
            val mgr=applicationContext.getSystemService(WifiManager::class.java)?:return
            val lock=mgr.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY,"TabletConnect:PcDisplay")
            lock.setReferenceCounted(false)
            lock.acquire()
            wifiLock=lock
            Log.i("TabletDisplay","WIFI_LOCK_REQUESTED")
        }catch(_:RuntimeException){Log.i("TabletDisplay","WIFI_LOCK_UNAVAILABLE")}
    }
    private fun releaseLatency(){
        val lock=wifiLock?:return
        try{
            if(lock.isHeld)lock.release()
            wifiLock=null
            Log.i("TabletDisplay","WIFI_LOCK_RELEASED")
        }catch(_:RuntimeException){Log.i("TabletDisplay","WIFI_LOCK_RELEASE_FAILED")}
    }
    @Volatile private var owner: Screen? = null
    @Volatile private var visible = false
    private var pictureW=0
    private var pictureH=0
    private var angle=0
    private var reverse=false
    private var fill=false
    private lateinit var scale:Button
    private lateinit var flip:Button
    private lateinit var actions:LinearLayout
    private var rendered = false
    private var title = "电脑扩展屏 / 镜像"
    private val hide = Runnable { if(rendered) actions.visibility=View.GONE }
    private fun dp(n:Int)=(resources.displayMetrics.density*n+.5f).toInt()
    private fun showExit(){
        actions.visibility=View.VISIBLE
        scale.visibility=if(rendered)View.VISIBLE else View.GONE
        flip.visibility=scale.visibility
        exit.removeCallbacks(hide)
        if(rendered)exit.postDelayed(hide,3500)
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        root=FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        video=SurfaceView(this).apply { setSecure(true); holder.addCallback(this@PcDisplayActivity) }
        root.addView(video,FrameLayout.LayoutParams(-1,-1,Gravity.CENTER))
        root.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_->fit() }
        cover=View(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(cover,FrameLayout.LayoutParams(-1,-1))
        val panel=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER }
        label=TextView(this).apply {
            setTextColor(Color.WHITE); textSize=18f;gravity=Gravity.CENTER
            setPadding(dp(24),dp(20),dp(24),dp(20))
            text="电脑扩展屏 / 镜像\n\n画面分辨率由电脑协商，声音留在电脑。\n仅接收所选电脑的画面，使用临时 Wi-Fi 直连。\n离开页面或锁屏即断开。"
        }
        start=Button(this).apply { text="等待电脑投屏";setOnClickListener { arm() } }
        panel.addView(label);panel.addView(start)
        root.addView(panel,FrameLayout.LayoutParams(-1,-2,Gravity.CENTER))
        exit=Button(this).apply { text="退出";setOnClickListener { finish() } }
        scale=Button(this).apply {
            text="填满屏幕";visibility=View.GONE
            setOnClickListener { fill=!fill;text=if(fill)"显示完整" else "填满屏幕";fit();showExit() }
        }
        flip=Button(this).apply {
            text="调转方向";visibility=View.GONE
            setOnClickListener { reverse=!reverse;fit();showExit() }
        }
        actions=LinearLayout(this).apply { addView(flip);addView(scale);addView(exit) }
        root.addView(actions,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.END))
        root.setOnClickListener { showExit() }
        setContentView(root)
        if(automatic!=null){
            label.text="正在接入电脑画面…"
            start.visibility=View.GONE
        }
    }
    private fun fit(){
        if(pictureW<=0||pictureH<=0||root.width<=0||root.height<=0)return
        val (rotation,w,h)=PcProjection.viewport(root.width,root.height,pictureW,pictureH,fill,reverse)
        if(angle!=rotation){
            angle=rotation
            owner?.rotateOutput()
        }
        val lp=video.layoutParams
        if(lp.width!=w||lp.height!=h){lp.width=w;lp.height=h;video.layoutParams=lp}
    }
    private fun resumeVisit(){
        val key=automatic?:return
        if(!visible||owner!=null||!video.holder.surface.isValid)return
        val session=GlobalKeyboard.current
        val p=session?.projection
        if(session==null||p==null||!p.matches(key)||isInMultiWindowMode){finish();return}
        val peer=session.peer
        val ticket=PeerLinks.route(peer)
        val link=TextSync.channels[peer.id]
        val pin=PeerLinks.pinned(peer)
        if(ticket==null||link==null||pin==null||!p.active()){finish();return}
        val screen=Screen(peer.id,ticket,link,pin)
        visit=p
        owner=screen
        if(!p.attach(key,screen)){owner=null;visit=null;finish();return}
        showScreen(screen)
    }
    private fun arm(){
        if(!visible||owner!=null||!video.holder.surface.isValid)return
        if(!PcDirect.permitted(this)){
            requestPermissions(arrayOf(PcDirect.permission),1)
            label.text="允许附近设备权限后，请重新点等待电脑投屏。"
            return
        }
        val peer=PeerLinks.selectedSendPeer(token)
        val ticket=peer?.let { PeerLinks.route(it) }
        val link=peer?.let { TextSync.channels[it.id] }
        if(peer==null||ticket==null||link==null||link.lanEndpoint()==null||PcDirect.capabilities(this)==0){
            label.text="请确认电脑已同步、Wi-Fi 已开启，返回电脑卡片重试。";return
        }
        if(PeerLinks.receiving||PeerLinks.lanInbox!=null||PeerLinks.synergy!=null||
            GlobalKeyboard.current!=null||TextSync.current!=null||PeerLinks.request(peer)!=null){
            label.text="请先结束当前共享、文件接收或待处理的键鼠请求。";return
        }
        if(isInMultiWindowMode){label.text="请先将跨端智联切换到全屏再接收电脑画面。";return}
        val screen=Screen(peer.id,ticket,link,PeerLinks.pinned(peer)?:return)
        owner=screen
        PeerLinks.synergy=link to screen
        showScreen(screen)
    }
    private fun showScreen(screen:Screen){
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.insetsController?.apply {
            systemBarsBehavior=WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsets.Type.systemBars())
        }
        if(automatic==null)label.text="请在 90 秒内从小米电脑管家发起\n\n融合设备中心 → 选择本平板 → 扩展屏幕到平板\n也可以选「镜像屏幕到平板」"
        start.visibility=View.GONE
        root.post(screen)
        Log.i("TabletDisplay","ARMED")
    }
    private inner class Screen(val id:String,val route:PcSendRoute,val parent:LyraChannel,val pin:String):PcProjection.Display,Runnable {
        // Use the whole display, even before the system bars disappear.
        private val panel=windowManager.maximumWindowMetrics.bounds.let {
            PcProjection.Panel(it.width(),it.height(),resources.displayMetrics.density)
        }
        private var initialWidth=0
        private var initialHeight=0
        private var generation=0
        private var started=false
        @Volatile private var videoReceiver:WfdReceiver?=null
        override fun videoOpen()=videoReceiver?.videoOpen()==true
        @Volatile private var joined=false
        private val ended=java.util.concurrent.atomic.AtomicBoolean()
        private var closing:PcProjection.ExitGuard.Exit?=null
        @Synchronized fun retire(){
            if(ended.compareAndSet(false,true)&&joined)
                closing=PcProjection.exits.ended(pin,SystemClock.elapsedRealtime())
        }
        @Synchronized override fun releaseConfirmed(){
            if(PcProjection.exits.confirmed(pin,closing))Log.i("TabletDisplay","READY_AGAIN")
        }
        private var frameDeadline=0L
        private val until=SystemClock.elapsedRealtime()+90000
        @Volatile private var playing=false
        override fun active()=!ended.get() && owner===this && visible && route.live() &&
            (if(automatic!=null)visit?.owns(this)==true else PeerLinks.synergy?.second===this) &&
            TextSync.channels[id]===parent && power.isInteractive && !guard.isDeviceLocked &&
            (playing||SystemClock.elapsedRealtime()<until)
        override fun run(){
            if(owner!==this)return
            if(!active())stop(if(SystemClock.elapsedRealtime()>=until&&!playing)"等待超时，请重新发起" else "显示连接已结束")
            else if(!rendered&&frameDeadline!=0L&&SystemClock.elapsedRealtime()>=frameDeadline)
                stop("未收到新画面，请重新连接")
            else root.postDelayed(this,300)
        }
        override fun direct()=QuickReceive.reserveKeyboard(applicationContext){
            active()&&PcDirect.permitted(applicationContext)&&!PeerLinks.receiving&&PeerLinks.lanInbox==null
        }?.also { joined=true }
        override fun width()=panel.width
        override fun height()=panel.height
        override fun dockWidth()=panel.dock
        override fun status(message:String){root.post { if(active()&&!rendered)label.text=message }}
        override fun observed(type:Int,validInput:Boolean){
            if(type==44)status("正在等待显示请求，请从电脑选择扩展屏幕或镜像。")
        }
        override fun mode(extended:Boolean){
            Log.i("TabletDisplay",if(extended)"EXTEND" else "CLONE")
            root.post { if(active()){
                title=if(extended)"扩展屏幕" else "镜像屏幕"
                exit.text="结束"+title
                if(!rendered)label.text=title+" · 正在确认分辨率"
            }}
        }
        private fun frame(ticket:Int){
            root.post {
                if(!active()||ticket!=generation||stream==null)return@post
                if(frameDeadline!=0L&&SystemClock.elapsedRealtime()>=frameDeadline){
                    stop("等待画面超时，请重新连接");return@post
                }
                playing=true
                requestLatency()
                rendered=true
                frameDeadline=0L
                cover.visibility=View.GONE
                label.visibility=View.GONE
                showExit()
                Log.i("TabletDisplay","FIRST_FRAME")
            }
        }
        private fun coverUntil(message:String,deadline:Long){
            frameDeadline=deadline
            rendered=false
            cover.visibility=View.VISIBLE
            label.visibility=View.VISIBLE
            label.text=message
            showExit()
        }
        private fun fitSource(width:Int,height:Int){
            pictureW=width;pictureH=height
            fit()
        }
        fun rotateOutput(){
            val receiver=stream?:return
            if(!active())return
            val ticket=++generation
            coverUntil("正在调整画面方向",SystemClock.elapsedRealtime()+12000L)
            receiver.pcFormat(initialWidth,initialHeight,angle){frame(ticket)}
        }
        override fun resize(width:Int,height:Int){
            root.post {
                if(!active())return@post
                // SourceConfirm and state 4 update the display aspect, not
                // the coded stream. Keep the last frame, SPS/PPS and queue.
                fitSource(width,height)
            }
        }
        override fun play(local:InetAddress,pc:InetAddress,port:Int,width:Int,height:Int){
            root.post {
                if(!active()||stream!=null||started)return@post
                initialWidth=width;initialHeight=height
                fitSource(width,height)
                started=true
                startStream(local,pc,port)
            }
        }
        private fun startStream(local:InetAddress,pc:InetAddress,port:Int){
            if(!active()||!video.holder.surface.isValid){stop("显示区域不可用");return}
            Log.i("TabletDisplay","CONFIRM")
            val ticket=++generation
            coverUntil(title+" · 连接视频",SystemClock.elapsedRealtime()+25000L)
            try{
                lateinit var receiver:WfdReceiver
                receiver=WfdReceiver.display(local,pc,port,initialWidth,initialHeight,video.holder.surface,object:WfdReceiver.Events{
                    override fun connected(){
                        root.post {
                            if(active()&&stream===receiver){
                                requestLatency()
                                if(generation==ticket&&!rendered)label.text=title+" · 等待首帧"
                            }
                        }
                    }
                    override fun firstFrame(){ frame(ticket) }
                    override fun ended(message:String){
                        root.post {
                            if(owner!==this@Screen||stream!==receiver)return@post
                            releaseLatency()
                            stream=null
                            stop(message)
                        }
                    }
                })
                receiver.displayRotation(angle)
                videoReceiver=receiver
                stream=receiver
                receiver.start()
            }catch(_:Exception){stop("无法启动电脑显示，请重新连接")}
        }
        override fun stopped(reason:String){
            retire()
            root.post { if(owner===this)stop(reason) }
        }
    }
    private fun stop(reason:String){
        releaseLatency()
        val old=owner?:return
        old.retire()
        owner=null
        root.removeCallbacks(old)
        if(PeerLinks.synergy?.second===old)PeerLinks.synergy=null
        visit?.detach(old)
        visit=null
        stream?.close();stream=null
        rendered=false;pictureW=0;pictureH=0;angle=0
        cover.visibility=View.VISIBLE
        window.insetsController?.show(WindowInsets.Type.systemBars())
        video.visibility=View.INVISIBLE
        video.post { if(visible&&owner==null)video.visibility=View.VISIBLE }
        label.visibility=View.VISIBLE
        label.text=reason
        start.visibility=View.VISIBLE;start.text="重新等待"
        exit.text="退出";showExit()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Log.i("TabletDisplay","CLOSED")
        if(automatic!=null&&!isFinishing)finishAndRemoveTask()
    }
    override fun onResume(){super.onResume();visible=true;video.visibility=View.VISIBLE;resumeVisit()}
    override fun onPause(){
        // Momentary focus loss (e.g. notification shade) is not a PC exit.
        if(automatic==null||isFinishing){visible=false;stop("已离开投屏页面，本次连接已结束")}
        super.onPause()
    }
    override fun onStop(){
        visible=false
        if(automatic!=null)stop("已离开投屏页面，本次连接已结束")
        super.onStop()
    }
    override fun surfaceCreated(holder:SurfaceHolder){resumeVisit()}
    override fun surfaceChanged(holder:SurfaceHolder,format:Int,width:Int,height:Int){}
    override fun surfaceDestroyed(holder:SurfaceHolder){stop("显示区域已关闭")}
}

/** A single verified PC child. The Intent carries only a one-use local
 * rendezvous token; endpoint and permission never come from its extras. */
internal class PcDisplayVisit(
    private val c:Context, private val pin:String, private val live:()->Boolean,
    private val notify:(String)->Unit, private val end:(String)->Unit
):PcProjection.Display{
    private val main=Handler(Looper.getMainLooper())
    private val key=java.util.UUID.randomUUID().toString()
    private val metrics=c.resources.displayMetrics
    private val panel=PcProjection.Panel(metrics.widthPixels,metrics.heightPixels,metrics.density)
    private val launch=Intent(c,PcDisplayActivity::class.java).setAction("local.tabletshare.DISPLAY."+key)
        .putExtra("projection_visit",key).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
    val open=PendingIntent.getActivity(c,74,launch,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
    @Volatile private var closed=false
    @Volatile private var screen:PcProjection.Display?=null
    @Volatile private var until=0L
    @Volatile var selected=false
        private set
    private var extended=false
    private var size:Pair<Int,Int>?=null
    private var queued:((PcProjection.Display)->Unit)?=null
    override fun width()=panel.width
    override fun height()=panel.height
    override fun dockWidth()=panel.dock
    override fun status(message:String){}
    override fun observed(type:Int,validInput:Boolean){}
    override fun direct():DirectUpgrade.Join?=null // reuse the authenticated transport
    override fun videoOpen()=screen?.videoOpen()==true
    override fun active()=!closed&&live()&&(!selected||screen!=null||SystemClock.elapsedRealtime()<until)
    fun matches(value:String)=selected&&!closed&&value==key
    fun owns(display:PcProjection.Display)=screen===display&&active()
    override fun mode(extended:Boolean){
        if(!active())return
        val first=!selected
        if(first){until=SystemClock.elapsedRealtime()+16000;selected=true}
        main.post {
            if(!active())return@post
            this.extended=extended
            val title=if(extended)"扩展屏幕" else "镜像屏幕"
            if(first){
                Log.i("TabletDisplay","BACKGROUND_OFFER")
                notify("点按显示 · "+title)
                if(android.provider.Settings.canDrawOverlays(c)){
                    runCatching{c.startActivity(launch)}.onFailure{Log.i("TabletDisplay","NOTIFICATION_ONLY")}
                }
            }else screen?.mode(extended)
        }
    }
    override fun play(local:InetAddress,pc:InetAddress,port:Int,width:Int,height:Int){
        main.post{
            if(!active())return@post
            val play={d:PcProjection.Display->d.play(local,pc,port,width,height)}
            val view=screen
            if(view!=null)play(view) else queued=play
        }
    }
    override fun resize(width:Int,height:Int){
        main.post{if(active()){size=width to height;screen?.resize(width,height)}}
    }
    fun attach(value:String,view:PcProjection.Display):Boolean{
        if(!matches(value)||screen!=null||!active())return false
        screen=view
        open.cancel()
        view.mode(extended)
        queued?.invoke(view);queued=null
        size?.let{view.resize(it.first,it.second)}
        notify(if(extended)"正在扩展屏幕" else "正在镜像屏幕")
        Log.i("TabletDisplay","BACKGROUND_ATTACHED")
        return true
    }
    fun attached()=screen!=null
    fun detach(view:PcProjection.Display){
        if(screen===view)stopped("已退出电脑投屏")
    }
    override fun stopped(reason:String){close(reason,true)}
    private var closing:PcProjection.ExitGuard.Exit?=null
    @Synchronized override fun releaseConfirmed(){
        if(PcProjection.exits.confirmed(pin,closing))Log.i("TabletDisplay","READY_AGAIN")
    }
    @Synchronized fun close(reason:String,signal:Boolean=false){
        if(closed)return
        closed=true
        if(selected)closing=PcProjection.exits.ended(pin,SystemClock.elapsedRealtime())
        main.post{
            open.cancel();queued=null
            screen?.stopped(reason)
            if(signal)end(reason)
        }
    }
}
