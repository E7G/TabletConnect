// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra

import android.app.Activity
import android.app.KeyguardManager
import android.graphics.Color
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
    private var stream: WfdReceiver? = null
    @Volatile private var owner: Screen? = null
    @Volatile private var visible = false
    private var aspect = 0f
    private var rendered = false
    private var title = "电脑扩展屏 / 镜像"
    private val hide = Runnable { if(rendered) exit.visibility=View.GONE }
    private fun dp(n:Int)=(resources.displayMetrics.density*n+.5f).toInt()
    private fun showExit(){
        exit.visibility=View.VISIBLE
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
            text="电脑扩展屏 / 镜像\n\n仅接收所选电脑的画面，声音留在电脑。\n本次使用临时 Wi-Fi 直连，离开页面或锁屏即断开。"
        }
        start=Button(this).apply { text="等待电脑投屏";setOnClickListener { arm() } }
        panel.addView(label);panel.addView(start)
        root.addView(panel,FrameLayout.LayoutParams(-1,-2,Gravity.CENTER))
        exit=Button(this).apply { text="退出";setOnClickListener { finish() } }
        root.addView(exit,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.END))
        root.setOnClickListener { showExit() }
        setContentView(root)
    }
    private fun fit(){
        if(aspect<=0||root.width<=0||root.height<=0)return
        val w=minOf(root.width,(root.height*aspect).toInt())
        val h=minOf(root.height,(w/aspect).toInt())
        val lp=video.layoutParams
        if(lp.width!=w||lp.height!=h){lp.width=w;lp.height=h;video.layoutParams=lp}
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
        val screen=Screen(peer.id,ticket,link)
        owner=screen
        PeerLinks.synergy=link to screen
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.insetsController?.apply {
            systemBarsBehavior=WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsets.Type.systemBars())
        }
        label.text="请在 90 秒内从小米电脑管家发起\n\n融合设备中心 → 选择本平板 → 扩展屏幕到平板\n也可以选「镜像屏幕到平板」"
        start.visibility=View.GONE
        root.post(screen)
        Log.i("TabletDisplay","ARMED")
    }
    private inner class Screen(val id:String,val route:PcSendRoute,val parent:LyraChannel):PcProjection.Display,Runnable {
        // Window content may still exclude the taskbar when the PC asks.
        private val bounds=windowManager.maximumWindowMetrics.bounds
        private val w=maxOf(bounds.width(),bounds.height())
        private val h=minOf(bounds.width(),bounds.height())
        private var sourceWidth=0
        private var sourceHeight=0
        private var generation=0
        private var reopen:(()->Unit)?=null
        private var pausedUntil=0L
        private var frameDeadline=0L
        private val dock=dp(60)
        private val until=SystemClock.elapsedRealtime()+90000
        @Volatile private var playing=false
        override fun active()=owner===this && visible && route.live() && PeerLinks.synergy?.second===this &&
            TextSync.channels[id]===parent && power.isInteractive && !guard.isDeviceLocked &&
            (playing||SystemClock.elapsedRealtime()<until)
        override fun run(){
            if(owner!==this)return
            if(!active())stop(if(SystemClock.elapsedRealtime()>=until&&!playing)"等待超时，请重新发起" else "显示连接已结束")
            else if(!rendered&&frameDeadline!=0L&&SystemClock.elapsedRealtime()>=frameDeadline)
                stop(if(pausedUntil!=0L)"电脑未恢复投屏，请重新连接" else "未收到新画面，请重新连接")
            else root.postDelayed(this,300)
        }
        override fun direct()=QuickReceive.reserveKeyboard(applicationContext){
            active()&&PcDirect.permitted(applicationContext)&&!PeerLinks.receiving&&PeerLinks.lanInbox==null
        }
        override fun width()=w
        override fun height()=h
        override fun dockWidth()=dock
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
                rendered=true
                frameDeadline=0L
                pausedUntil=0L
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
            sourceWidth=width;sourceHeight=height
            aspect=width.toFloat()/height
            fit()
        }
        private fun resetDecoder(message:String,deadline:Long){
            val ticket=++generation
            coverUntil(message,deadline)
            stream?.pcFormat(sourceWidth,sourceHeight){frame(ticket)}
        }
        override fun resize(width:Int,height:Int){
            root.post {
                if(!active())return@post
                fitSource(width,height)
                if(stream!=null){
                    val limit=SystemClock.elapsedRealtime()+12000L
                    resetDecoder("正在切换显示尺寸",if(pausedUntil==0L)limit else minOf(limit,pausedUntil))
                }
            }
        }
        override fun pause(){
            root.post {
                if(!active()||sourceWidth==0||pausedUntil!=0L)return@post
                pausedUntil=SystemClock.elapsedRealtime()+5000L
                resetDecoder("电脑正在切换显示，等待恢复",pausedUntil)
                Log.i("TabletDisplay","PAUSED")
            }
        }
        override fun resumeDisplay(){
            // A peer-confirmed restart may reuse the original peer and port,
            // but never redial from a timer or from a stale activity.
            root.post {
                if(!active()||pausedUntil==0L||SystemClock.elapsedRealtime()>=pausedUntil)return@post
                if(stream==null){
                    val restart=reopen?:return@post
                    pausedUntil=0L
                    restart()
                }
            }
        }
        override fun play(local:InetAddress,pc:InetAddress,port:Int,width:Int,height:Int){
            root.post {
                if(!active()||stream!=null||reopen!=null)return@post
                fitSource(width,height)
                reopen={startStream(local,pc,port)}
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
                receiver=WfdReceiver.display(local,pc,port,sourceWidth,sourceHeight,video.holder.surface,object:WfdReceiver.Events{
                    override fun connected(){
                        root.post {if(active()&&stream===receiver&&generation==ticket&&!rendered)label.text=title+" · 等待首帧"}
                    }
                    override fun firstFrame(){ frame(ticket) }
                    override fun ended(message:String){
                        root.post {
                            if(owner!==this@Screen||stream!==receiver)return@post
                            stream=null
                            if(pausedUntil==0L||SystemClock.elapsedRealtime()>=pausedUntil)stop(message)
                        }
                    }
                })
                stream=receiver
                receiver.start()
            }catch(_:Exception){stop("无法启动电脑显示，请重新连接")}
        }
        override fun stopped(reason:String){root.post { if(owner===this)stop(reason) }}
    }
    private fun stop(reason:String){
        val old=owner?:return
        owner=null
        root.removeCallbacks(old)
        if(PeerLinks.synergy?.second===old)PeerLinks.synergy=null
        stream?.close();stream=null
        rendered=false;aspect=0f
        cover.visibility=View.VISIBLE
        window.insetsController?.show(WindowInsets.Type.systemBars())
        video.visibility=View.INVISIBLE
        video.post { if(visible&&owner==null)video.visibility=View.VISIBLE }
        label.visibility=View.VISIBLE;label.text=reason
        start.visibility=View.VISIBLE;start.text="重新等待"
        exit.text="退出";showExit()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Log.i("TabletDisplay","CLOSED")
    }
    override fun onResume(){super.onResume();visible=true;video.visibility=View.VISIBLE}
    override fun onPause(){visible=false;stop("已离开投屏页面，本次连接已结束");super.onPause()}
    override fun surfaceCreated(holder:SurfaceHolder){}
    override fun surfaceChanged(holder:SurfaceHolder,format:Int,width:Int,height:Int){}
    override fun surfaceDestroyed(holder:SurfaceHolder){stop("显示区域已关闭")}
}
