// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal enum class HubPage(val title:String){
    HOME("设备详情"), DISPLAY("扩展屏与镜像"), KEYS("键鼠共享"), RELAY("应用接力"),
    DESKTOP("妙享桌面"), FILES("小米互传"), CLIP("跨设备剪贴板"),
    NOTICES("手机通知"),
    FIND("响铃查找"), MANAGE("管理设备")
}

// Original device illustrations. No firmware artwork, screenshots or peer photos.
@Composable internal fun DeviceArt(type:Int, modifier:Modifier){
    Canvas(modifier){
        val phone=type==1
        val laptop=type==4||type==14||type==21
        val aspect=when{phone->.50f;laptop->1.62f;else->1.42f}
        val h=minOf(size.height*.88f,size.width*.84f/aspect)
        val w=h*aspect
        val left=center.x-w/2
        val top=center.y-h/2-if(laptop)h*.04f else 0f
        val start=Offset(left,top)
        val corner=CornerRadius(h*if(phone).085f else .06f)
        val border=h*.035f
        val tones=when{
            phone->listOf(0xffb9fbf0,0xff6bb6fb,0xff394be1)
            laptop->listOf(0xffb5dcff,0xff637cfd,0xff5244cf)
            else->listOf(0xff92f2eb,0xff2dacea,0xff4855cd)
        }.map{Color(it)}
        drawRoundRect(Color(0xff98a6bd),start,Size(w,h),corner)
        drawRoundRect(Color(0xff17243c),start+Offset(border*.35f,border*.35f),
            Size(w-border*.7f,h-border*.7f),corner)
        val glass=RoundRect(Rect(start+Offset(border,border),Size(w-2*border,h-2*border)),
            CornerRadius(corner.x*.7f))
        val path=Path().apply{ addRoundRect(glass) }
        drawPath(path,Brush.linearGradient(tones,start,Offset(left+w,top+h)))
        clipPath(path){
            drawCircle(Color.White.copy(.23f),h*.72f,Offset(left+w*.13f,top-h*.07f))
            drawCircle(Color.White.copy(.14f),h*.72f,Offset(left+w,top+h*1.14f))
        }
        if(phone)drawCircle(Color(0xff1b243a),h*.017f,Offset(center.x,top+h*.065f))
        if(laptop){
            drawRoundRect(Color(0xff8998b0),Offset(left-w*.07f,top+h*.98f),Size(w*1.14f,h*.073f),CornerRadius(h*.04f))
            drawLine(Color(0xffdbe6f9),Offset(left-w*.06f,top+h),Offset(left+w*1.06f,top+h),h*.022f,StrokeCap.Round)
        }
    }
}

internal class DeviceToolsScope {
    internal class Tool(val page:HubPage,val sub:String,val enabled:Boolean,val active:Boolean,val onTap:()->Unit)
    internal val items=mutableListOf<Tool>()
    fun action(page:HubPage,sub:String="",enabled:Boolean=true,active:Boolean=false,onTap:()->Unit){
        items.add(Tool(page,sub,enabled,active,onTap))
    }
}

@Composable internal fun DeviceTools(content:DeviceToolsScope.()->Unit){
    val actions=DeviceToolsScope().apply(content).items
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val columns=if(HubLayout.pairedActions(maxWidth.value,LocalDensity.current.fontScale))2 else 1
        Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
            // Determine height after assigning the final column width. FlowRow's
            // weighted intrinsic pass used a narrow label and inflated every row.
            actions.chunked(columns).forEach{ group->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    group.forEach{ item-> key(item.page){ HubAction(item) } }
                }
            }
        }
    }
}

@Composable private fun RowScope.HubAction(item:DeviceToolsScope.Tool) {
    val page=item.page
    val label=page.title
    val sub=item.sub
    val enabled=item.enabled
    val active=item.active
    val onTap=item.onTap
    val colors=MaterialTheme.colorScheme
    val accent=when(page){
        HubPage.NOTICES,HubPage.FIND -> Color(0xffe98822)
        HubPage.RELAY,HubPage.KEYS -> Color(0xff795bdb)
        HubPage.MANAGE -> Color(0xff68768f)
        else -> Color(0xff3378ef)
    }
    val shape=RoundedCornerShape(20.dp)
    Row(Modifier.weight(1f).fillMaxHeight().clip(shape).background(if(active) colors.primary else colors.surfaceContainerLow)
        .clickable(enabled=enabled,role=Role.Button,onClick=onTap)
        .padding(horizontal=14.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.size(38.dp).background(if(active) colors.onPrimary.copy(.18f)
            else if(enabled)accent else colors.onSurface.copy(.22f),CircleShape),contentAlignment=Alignment.Center){
            val ink=if(active)colors.onPrimary else Color.White
            if(page in listOf(HubPage.DISPLAY,HubPage.KEYS,HubPage.CLIP)){
                Canvas(Modifier.size(22.dp)){
                    val u=size.width/24
                    fun line(a:Int,b:Int,c:Int,d:Int)=drawLine(ink,Offset(a*u,b*u),Offset(c*u,d*u),1.7f*u,StrokeCap.Round)
                    fun rect(x:Int,y:Int,w:Int,h:Int)=drawRoundRect(ink,Offset(x*u,y*u),Size(w*u,h*u),CornerRadius(u*2),style=Stroke(u*1.7f))
                    when(page){
                        HubPage.DISPLAY->{rect(2,4,20,13);line(12,17,12,20);line(7,20,17,20)}
                        HubPage.KEYS->{rect(1,5,22,14);line(8,16,16,16);for(i in 5..19 step 4)for(k in listOf(9,12))line(i,k,i+1,k)}
                        HubPage.CLIP->{rect(5,4,14,17);rect(9,2,6,4);line(9,11,15,11);line(9,15,13,15)}
                        else -> Unit
                    }
                }
            }else Icon(when(page){
                HubPage.FIND->Icons.Rounded.LocationOn
                HubPage.FILES->Icons.Rounded.Share
                HubPage.RELAY->Icons.Rounded.PlayArrow
                HubPage.MANAGE->Icons.Rounded.Settings
                HubPage.NOTICES->Icons.Rounded.Notifications
                else->Icons.Rounded.Home
            },null,Modifier.size(21.dp),tint=ink)
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)){
            Text(label,fontSize=16.sp,fontWeight=FontWeight.Medium,
                color=if(active)colors.onPrimary else colors.onSurface.copy(if(enabled)1f else .62f))
            if(sub.isNotBlank())Text(sub,fontSize=13.sp,lineHeight=18.sp,
                color=if(active)colors.onPrimary else colors.onSurfaceVariant,modifier=Modifier.padding(top=2.dp))
        }
        if(enabled)Icon(Icons.Rounded.KeyboardArrowRight,null,tint=if(active)colors.onPrimary else colors.onSurfaceVariant)
    }
}

@Composable internal fun DeviceSheet(label:String,kind:String,type:Int,linked:Boolean,connecting:Boolean,
    power:DevicePower?,page:HubPage,back:()->Unit,close:()->Unit,manage:()->Unit,
    content:@Composable ColumnScope.()->Unit){
    val overview=page==HubPage.HOME
    val colors=MaterialTheme.colorScheme
    val homeScroll=rememberScrollState()
    Dialog(onDismissRequest=back,properties=DialogProperties(usePlatformDefaultWidth=false)){
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding(),contentAlignment=Alignment.Center){
            Box(Modifier.matchParentSize().clickable(
                interactionSource=remember{androidx.compose.foundation.interaction.MutableInteractionSource()},
                indication=null,onClickLabel="返回",onClick=back))
            val split=maxWidth>=760.dp && maxWidth>maxHeight && LocalDensity.current.fontScale<=1.35f
            val gutter=if(maxWidth<460.dp || maxHeight<480.dp)0.dp else 24.dp
            val width=minOf(if(split)944.dp else 580.dp,maxWidth-gutter*2)
            val height=minOf(810.dp,maxHeight-gutter*2)
            val art=if(isSystemInDarkTheme())Color(0xff1c2639) else Color(0xffe3eeff)
            Surface(Modifier.size(width,height),shape=RoundedCornerShape(if(gutter==0.dp)0.dp else 32.dp),color=colors.surface){
                Row{
                    if(split) Column(Modifier.fillMaxHeight().width(width*.36f).background(
                        Brush.verticalGradient(listOf(art,colors.surface))).verticalScroll(rememberScrollState()).padding(24.dp),
                        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                        Spacer(Modifier.height((height*.18f).coerceAtMost(106.dp)))
                        DeviceArt(type,Modifier.fillMaxWidth().height((height*.30f).coerceAtMost(172.dp)))
                        Spacer(Modifier.height(20.dp))
                        Text(label,fontWeight=FontWeight.SemiBold,fontSize=21.sp,
                            textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                        Text(kind,color=colors.onSurfaceVariant,fontSize=14.sp)
                        Spacer(Modifier.height(12.dp))
                        DeviceStatus(linked,connecting,power)
                    }
                    Column(Modifier.fillMaxHeight().weight(1f)){
                        Row(Modifier.fillMaxWidth().padding(start=8.dp,end=8.dp).heightIn(min=62.dp),
                            verticalAlignment=Alignment.CenterVertically){
                            IconButton(onClick=back){
                                Icon(if(overview)Icons.Rounded.Close else Icons.Rounded.KeyboardArrowLeft,
                                    if(overview)"关闭" else "返回设备详情")
                            }
                            Text(page.title,Modifier.weight(1f),fontWeight=FontWeight.SemiBold,fontSize=19.sp)
                            if(overview&&linked)IconButton(onClick=manage){Icon(Icons.Rounded.Settings,"管理设备")}
                            if(!overview)IconButton(onClick=close){Icon(Icons.Rounded.Close,"关闭详情")}
                        }
                        key(page){
                            val scroll=if(overview)homeScroll else rememberScrollState()
                            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll)
                                .padding(horizontal=if(width<400.dp)14.dp else 22.dp).padding(bottom=24.dp),
                                verticalArrangement=Arrangement.spacedBy(10.dp)){
                                if(overview&&!split){
                                    Row(Modifier.fillMaxWidth().padding(bottom=6.dp).background(art,RoundedCornerShape(22.dp))
                                        .padding(16.dp),verticalAlignment=Alignment.CenterVertically){
                                        DeviceArt(type,Modifier.width(78.dp).height(74.dp))
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)){
                                            Text(label,fontWeight=FontWeight.SemiBold,fontSize=19.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                                            DeviceStatus(linked,connecting,power)
                                        }
                                    }
                                }
                                if(overview)content()
                                else Column(Modifier.fillMaxWidth().background(colors.surfaceContainerLow,RoundedCornerShape(22.dp)).padding(16.dp),
                                    verticalArrangement=Arrangement.spacedBy(10.dp),content=content)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun DeviceStatus(linked:Boolean,connecting:Boolean,power:DevicePower?){
    Row(verticalAlignment=Alignment.CenterVertically){
        if(connecting)CircularProgressIndicator(Modifier.size(14.dp),strokeWidth=2.dp)
        else Spacer(Modifier.size(8.dp).background(if(linked)Color(0xff24bc88) else MaterialTheme.colorScheme.outline,CircleShape))
        Spacer(Modifier.width(6.dp))
        val state=when{linked->"已同步";connecting->"正在连接";else->"未连接"}
        Text(state+(power?.let{"  ·  "+it.label}?:""),fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
