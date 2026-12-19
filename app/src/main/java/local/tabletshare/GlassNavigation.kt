// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.animation.ValueAnimator
import android.app.Activity
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.*
import java.util.function.IntConsumer
import kotlin.math.*

/** Independent navigation material: drag previews a tab, releasing commits it. */
class GlassNavigation(private val activity: Activity, private val choose: IntConsumer) : FrameLayout(activity) {
    private val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val accent = if (night) 0xff7babff.toInt() else 0xff1765df.toInt()
    private val ink = if (night) 0xfff3f4f7.toInt() else 0xff16181d.toInt()
    private val material = FrameLayout(activity)
    private val frost = ImageView(activity)
    private val lensClip = Path()
    private val lensClipBounds = RectF()
    private val pill = GlassLensView()
    private val items = object : LinearLayout(activity) {
        override fun dispatchDraw(canvas: Canvas) {
            val saved = canvas.save()
            // The lens renders the foreground it covers, so enlarged glyphs never
            // leave an unscaled duplicate underneath them.
            canvas.clipOutPath(lensClip)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(saved)
        }
    }
    private val activeItems = LinearLayout(activity)
    private var activeSnapshot: Bitmap? = null
    private var source: View? = null
    private var sample: Bitmap? = null
    private var index = 0
    private var position = 0f
    private var destination = 0f
    private var velocity = 0f
    private var running = false
    private var frameTime = 0L
    private var pointer = -1
    private var originX = 0f
    private var dragOffset = 0f
    private var moved = false
    private var pressed = false
    private var pressPosition = 0f
    private var pressVelocity = 0f
    private var pressDestination = 0f
    private var tracker: VelocityTracker? = null
    private var needsCapture = false
    private var lastSelected = -1
    private val cell: Float get() = (width - dp(12)).coerceAtLeast(0) / 3f
    private fun dp(value: Int) = Ui.dp(activity, value.toFloat())
    init {
        clipChildren = false; clipToPadding = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val shell = GradientDrawable(GradientDrawable.Orientation.TL_BR, if (night) intArrayOf(0x90393c44.toInt(),0x80272a30.toInt()) else intArrayOf(0x86ffffff.toInt(),0x66ffffff))
        shell.cornerRadius = dp(36).toFloat(); shell.setStroke(dp(1), if (night) 0x426f727a else 0xd9ffffff.toInt())
        material.background = shell; material.clipToOutline = true; material.elevation = dp(8).toFloat()
        material.outlineAmbientShadowColor = 0x362c3444; material.outlineSpotShadowColor = 0x362c3444
        addView(material, LayoutParams(-1,-1))
        frost.scaleType = ImageView.ScaleType.FIT_XY
        frost.setRenderEffect(RenderEffect.createBlurEffect(dp(10).toFloat(), dp(10).toFloat(), Shader.TileMode.CLAMP))
        material.addView(frost, LayoutParams(-1,-1))
        material.addView(View(activity).apply { setBackgroundColor(if (night) 0xa322242a.toInt() else 0x9cffffff.toInt()) }, LayoutParams(-1,-1))
        pill.elevation = dp(14).toFloat(); addView(pill, LayoutParams(1, dp(90)))
        items.setPadding(dp(6),dp(5),dp(6),dp(5))
        activeItems.setPadding(dp(6),dp(5),dp(6),dp(5))
        val names = arrayOf("小米互传","妙享桌面","设置")
        val assets = arrayOf("nav_share","nav_devices","nav_settings")
        names.forEachIndexed { i, name ->
            val item = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; isFocusable = true; contentDescription = name; setOnClickListener { select(i, true); choose.accept(i) } }
            val icon = ImageView(activity).apply { setImageResource(Ui.drawable(activity,assets[i]));setColorFilter(ink); importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO }
            item.addView(icon,LinearLayout.LayoutParams(dp(22),dp(22)))
            val label = TextView(activity).apply { text=name; textSize=11.5f;setTextColor(ink);includeFontPadding=false;gravity=Gravity.CENTER;maxLines=1;importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO }
            item.addView(label,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(3) })
            items.addView(item,LinearLayout.LayoutParams(0,-1,1f))
            val highlighted = LinearLayout(activity).apply { orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER }
            highlighted.addView(ImageView(activity).apply { setImageResource(Ui.drawable(activity,assets[i]));setColorFilter(accent) },LinearLayout.LayoutParams(dp(22),dp(22)))
            highlighted.addView(TextView(activity).apply { text=name;textSize=11.5f;setTextColor(accent);includeFontPadding=false;gravity=Gravity.CENTER;maxLines=1 },LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(3) })
            activeItems.addView(highlighted,LinearLayout.LayoutParams(0,-1,1f))
        }
        items.elevation=dp(12).toFloat();addView(items,LayoutParams(-1,-1));updateSelection()
    }
    fun backdrop(view: View) { source=view;capture() }
    /** Backdrop recording never competes with the finger or the release spring. */
    fun capture() {
        needsCapture=true
        removeCallbacks(idleCapture)
        if(!running && !pressed) postDelayed(idleCapture,140)
    }
    private val idleCapture=Runnable { if(!running && !pressed && needsCapture && isAttachedToWindow){needsCapture=false;refreshBackdrop()} }
    private fun refreshBackdrop() {
        val view=source ?: return
        if (width==0 || height==0 || !isAttachedToWindow) return
        val w=max(1,width/3);val h=max(1,height/3)
        var bitmap=sample
        if (bitmap==null || bitmap.width!=w || bitmap.height!=h) { bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);sample=bitmap }
        bitmap.eraseColor(if (night) 0xff222429.toInt() else 0xfff5f6f8.toInt())
        val here=IntArray(2);val there=IntArray(2);getLocationInWindow(here);view.getLocationInWindow(there)
        try { val canvas=Canvas(bitmap);canvas.scale(1/3f,1/3f);canvas.translate((there[0]-here[0]).toFloat(),(there[1]-here[1]).toFloat());view.draw(canvas);frost.setImageBitmap(bitmap);frost.invalidate() }
        catch (_: RuntimeException) { frost.setImageDrawable(null) }
    }
    fun select(next: Int, animate: Boolean) {
        index=next.coerceIn(0,2);updateSelection();destination=cell*index
        if (!animate || !ValueAnimator.areAnimatorsEnabled()) { position=destination;velocity=0f;applyPose() } else startSpring()
        capture()
    }
    private fun updateSelection() {
        if(index!=lastSelected){lastSelected=index;repeat(3){i->items.getChildAt(i).isSelected=i==index;items.getChildAt(i).stateDescription=if(i==index)"已选择" else null}}
    }
    private fun applyPose() {
        pill.translationX=position
        pill.updateShape(pressPosition)
        lensClipBounds.set(pill.visualBounds)
        lensClipBounds.offset(pill.left+position,pill.top.toFloat())
        lensClip.rewind()
        lensClip.addRoundRect(lensClipBounds,lensClipBounds.height()/2,lensClipBounds.height()/2,Path.Direction.CW)
        items.invalidate()
    }
    private fun pressure(value: Boolean) {
        pressed=value;pressDestination=if(value)1f else 0f;removeCallbacks(idleCapture)
        if(ValueAnimator.areAnimatorsEnabled())startSpring() else {pressPosition=pressDestination;pressVelocity=0f;if(!moved){position=destination;velocity=0f};applyPose()}
    }
    private fun startSpring() { if(running)return;running=true;frameTime=0L;Choreographer.getInstance().postFrameCallback(spring) }
    private val spring=object:Choreographer.FrameCallback {
        override fun doFrame(time:Long){
            if(!running)return
            var remaining=if(frameTime==0L)1/120f else ((time-frameTime)/1e9f).coerceIn(.001f,.034f)
            frameTime=time
            while(remaining>0){
                val dt=min(remaining,1/240f);remaining-=dt
                if(!(pressed&&moved)){velocity+=(700f*(destination-position)-45.5f*velocity)*dt;position+=velocity*dt}
                val stiffness=if(pressed)1100f else 500f
                val damping=if(pressed)66.3f else 40f
                pressVelocity+=(stiffness*(pressDestination-pressPosition)-damping*pressVelocity)*dt
                pressPosition=(pressPosition+pressVelocity*dt).coerceIn(-.06f,1.08f)
            }
            applyPose()
            val xDone=(pressed&&moved)||(abs(destination-position)<.15f&&abs(velocity)<.3f)
            val pDone=abs(pressDestination-pressPosition)<.0015f&&abs(pressVelocity)<.012f
            if(xDone&&pDone){if(!(pressed&&moved)){position=destination;velocity=0f};pressPosition=pressDestination;pressVelocity=0f;running=false;applyPose();if(needsCapture&&!pressed)postDelayed(idleCapture,140)}
            else Choreographer.getInstance().postFrameCallback(this)
        }
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){
        super.onSizeChanged(w,h,oldw,oldh)
        (pill.layoutParams as LayoutParams).also{it.width=cell.roundToInt()+dp(12);it.height=dp(90);it.topMargin=(h-it.height)/2;pill.layoutParams=it}
        activeItems.measure(MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(h,MeasureSpec.EXACTLY))
        activeItems.layout(0,0,w,h)
        if(w>0&&h>0){activeSnapshot=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).also{activeItems.draw(Canvas(it))}}
        position=cell*index;destination=position;post { select(index,false) }
    }
    override fun onLayout(changed:Boolean,left:Int,top:Int,right:Int,bottom:Int){super.onLayout(changed,left,top,right,bottom);applyPose()}

    /** Capsule geometry is redrawn at its new height; scaling a rounded rectangle
     * would distort the end caps. Material and foreground share the same contour. */
    private inner class GlassLensView : View(activity) {
        val visualBounds = RectF()
        private val path = Path()
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style=Paint.Style.STROKE;strokeWidth=resources.displayMetrics.density*.75f }
        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val texturePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val shadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val matrix = Matrix()
        private val shadeMatrix = Matrix()
        private val shade = LinearGradient(0f,0f,0f,1f,intArrayOf(0x38424b5b,0x0f687480,0x00ffffff,0x30ffffff),floatArrayOf(0f,.2f,.46f,1f),Shader.TileMode.CLAMP)
        private var texture: Bitmap? = null
        private var textureShader: BitmapShader? = null
        private var light: Shader? = null
        private var lift = 0f
        init {
            importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO
            outlineAmbientShadowColor=0x30313a48
            outlineSpotShadowColor=0x30313a48
            outlineProvider=object:ViewOutlineProvider(){override fun getOutline(view:View,outline:Outline){
                outline.setRoundRect(visualBounds.left.roundToInt(),visualBounds.top.roundToInt(),visualBounds.right.roundToInt(),visualBounds.bottom.roundToInt(),visualBounds.height()/2)
                outline.alpha=.32f*lift.coerceIn(0f,1f)
            }}
        }
        override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){
            light=LinearGradient(0f,0f,w.toFloat(),h.toFloat(),intArrayOf(Color.WHITE,0x386b7482,0x186b7482,0xc8ffffff.toInt()),floatArrayOf(0f,.42f,.65f,1f),Shader.TileMode.CLAMP)
        }
        fun updateShape(value:Float){
            lift=value.coerceIn(0f,1.04f)
            val restingWidth=min(cell-dp(4),dp(102).toFloat()).coerceAtLeast(dp(48).toFloat())
            val restingHeight=(this@GlassNavigation.height-dp(12)).coerceAtLeast(dp(40)).toFloat()
            val lensWidth=restingWidth+dp(6)*lift
            val lensHeight=restingHeight+dp(22)*lift
            visualBounds.set((width-lensWidth)/2,(height-lensHeight)/2,(width+lensWidth)/2,(height+lensHeight)/2)
            path.rewind();path.addRoundRect(visualBounds,lensHeight/2,lensHeight/2,Path.Direction.CW)
            invalidateOutline();invalidate()
        }
        override fun onDraw(canvas:Canvas){
            val amount=lift.coerceIn(0f,1f)
            val radius=visualBounds.height()/2
            val saved=canvas.save();canvas.clipPath(path)
            // Sample the same backdrop as the shell. No capture or bitmap creation
            // is performed on the touch/frame path.
            sample?.let { bitmap ->
                if(texture!==bitmap){texture=bitmap;textureShader=BitmapShader(bitmap,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP)}
                matrix.setScale(this@GlassNavigation.width.toFloat()/bitmap.width,this@GlassNavigation.height.toFloat()/bitmap.height)
                matrix.postTranslate(-left-position,-top.toFloat());textureShader?.setLocalMatrix(matrix)
                texturePaint.shader=textureShader;canvas.drawRoundRect(visualBounds,radius,radius,texturePaint)
            }
            fill.shader=null
            fill.color=if(night)0xff3b3f47.toInt() else 0xffe5e6e9.toInt()
            fill.alpha=((1-amount)*255).roundToInt();canvas.drawRoundRect(visualBounds,radius,radius,fill)
            fill.color=if(night)0xff303640.toInt() else Color.WHITE
            fill.alpha=(amount*155).roundToInt();canvas.drawRoundRect(visualBounds,radius,radius,fill)
            shadeMatrix.setScale(1f,visualBounds.height());shadeMatrix.postTranslate(0f,visualBounds.top)
            shade.setLocalMatrix(shadeMatrix);shadePaint.shader=shade;shadePaint.alpha=(amount*255).roundToInt()
            canvas.drawRoundRect(visualBounds,radius,radius,shadePaint)
            activeSnapshot?.let { bitmap ->
                val contentSave=canvas.save()
                val magnification=1f+.055f*amount
                canvas.scale(magnification,magnification,width/2f,height/2f)
                canvas.drawBitmap(bitmap,-left-position,-top.toFloat(),bitmapPaint)
                canvas.restoreToCount(contentSave)
            }
            canvas.restoreToCount(saved)
            edge.shader=light;edge.alpha=(amount*220).roundToInt()
            canvas.drawRoundRect(visualBounds,radius,radius,edge)
        }
    }
    override fun onInterceptTouchEvent(event:MotionEvent)=event.actionMasked==MotionEvent.ACTION_DOWN || pointer>=0
    override fun onTouchEvent(event:MotionEvent):Boolean {
        if(cell<=0)return false
        if(event.actionMasked!=MotionEvent.ACTION_DOWN&&pointer<0)return false
        tracker?.addMovement(event)
        when(event.actionMasked){
            MotionEvent.ACTION_DOWN->{tracker?.recycle();tracker=VelocityTracker.obtain().also{it.addMovement(event)};pointer=event.getPointerId(0);originX=event.x;moved=false;destination=cell*((event.x-dp(6))/cell).toInt().coerceIn(0,2);pressure(true);parent?.requestDisallowInterceptTouchEvent(true);return true}
            MotionEvent.ACTION_MOVE->{
                val at=event.findPointerIndex(pointer);if(at<0)return true
                val x=event.getX(at)
                if(!moved && abs(x-originX)>ViewConfiguration.get(context).scaledTouchSlop){
                    // Pick up the lens where it is, even when grabbed near an edge
                    // or during a return spring. Never snap its centre to the finger.
                    dragOffset=x-dp(6)-cell/2-position
                    moved=true
                    velocity=0f
                }
                if(moved){val raw=x-dp(6)-cell/2-dragOffset;position=when{raw<0->rubber(raw);raw>cell*2->cell*2+rubber(raw-cell*2);else->raw};applyPose()}
                return true
            }
            MotionEvent.ACTION_UP->{tracker?.computeCurrentVelocity(1000);if(moved)velocity=(tracker?.getXVelocity(pointer)?:0f).coerceIn(-cell*4,cell*4);val next=if(moved)((position+velocity*.025f)/cell).roundToInt().coerceIn(0,2)else((event.x-dp(6))/cell).toInt().coerceIn(0,2);pointer=-1;tracker?.recycle();tracker=null;pressure(false);parent?.requestDisallowInterceptTouchEvent(false);if(event.y in -dp(20).toFloat()..height+dp(20).toFloat()){select(next,true);choose.accept(next);performClick()}else select(index,true);return true}
            MotionEvent.ACTION_POINTER_UP->{if(event.getPointerId(event.actionIndex)==pointer)cancelTouch();return true}
            MotionEvent.ACTION_CANCEL->{cancelTouch();return true}
        }
        return true
    }
    private fun rubber(excess:Float)=.35f*excess/(1+abs(excess)/dp(48))
    private fun cancelTouch(){pointer=-1;tracker?.recycle();tracker=null;pressure(false);select(index,true);parent?.requestDisallowInterceptTouchEvent(false)}
    override fun performClick():Boolean {super.performClick();return true}
    override fun onDetachedFromWindow(){running=false;pointer=-1;pressed=false;moved=false;pressPosition=0f;pressDestination=0f;pressVelocity=0f;velocity=0f;Choreographer.getInstance().removeFrameCallback(spring);removeCallbacks(idleCapture);tracker?.recycle();tracker=null;super.onDetachedFromWindow()}
}
