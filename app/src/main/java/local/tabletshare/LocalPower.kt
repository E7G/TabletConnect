// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect

internal data class DevicePower(val percent:Int, val charging:Boolean?, val full:Boolean=false, val plugged:Int=-1) {
    val label get() = when {
        full -> "$percent% · 已充满"
        charging==true -> "$percent% · 充电中"
        plugged>0 && charging==false -> "$percent% · 已接电，未充电"
        plugged>0 -> "$percent% · 已接电"
        else -> "$percent%"
    }
    val source get()=when(plugged){
        BatteryManager.BATTERY_PLUGGED_AC -> "电源适配器"
        BatteryManager.BATTERY_PLUGGED_USB -> "USB 供电"
        BatteryManager.BATTERY_PLUGGED_WIRELESS -> "无线供电"
        BatteryManager.BATTERY_PLUGGED_DOCK -> "底座供电"
        else -> null
    }
}

internal class LocalPower(private val update:(DevicePower?)->Unit) : BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        if(intent.action!=Intent.ACTION_BATTERY_CHANGED)return
        val level=intent.getIntExtra(BatteryManager.EXTRA_LEVEL,-1)
        val scale=intent.getIntExtra(BatteryManager.EXTRA_SCALE,-1)
        val status=intent.getIntExtra(BatteryManager.EXTRA_STATUS,BatteryManager.BATTERY_STATUS_UNKNOWN)
        if(!intent.getBooleanExtra(BatteryManager.EXTRA_PRESENT,true)||scale<=0||level !in 0..scale){
            update(null)
            return
        }
        val charging=when(status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> true
            BatteryManager.BATTERY_STATUS_UNKNOWN -> null
            else -> false
        }
        update(DevicePower(((100L*level+scale/2)/scale).toInt(),charging,
            status==BatteryManager.BATTERY_STATUS_FULL,intent.getIntExtra(BatteryManager.EXTRA_PLUGGED,-1)))
    }
    fun register(c:Context) {
        c.registerReceiver(this,IntentFilter(Intent.ACTION_BATTERY_CHANGED),Context.RECEIVER_NOT_EXPORTED)
    }
}

@Composable internal fun localPower():DevicePower? {
    val context=LocalContext.current
    var power by remember(context){mutableStateOf<DevicePower?>(null)}
    LifecycleResumeEffect(context) {
        val watch=LocalPower{power=it}
        watch.register(context)
        onPauseOrDispose { context.unregisterReceiver(watch) }
    }
    return power
}
