// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import androidx.compose.runtime.*
import local.tabletshare.lyra.LanDiscovery
import local.tabletshare.lyra.ReconnectPolicy

// Index by short discovery ID only for lookups. A match still needs the full
// certified ID, correct account and type, and a freshly authenticated session.
internal object AutoLinks {
    private const val STORE = "verified_reconnect_v1"
    private fun prefs(c: Context) = c.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    private var revision by mutableIntStateOf(0)
    // Network-thread check. Do not trust a display name, IP or discovery ID alone.
    fun rememberedComputer(c:Context,id:String,type:Int,full:String):Boolean {
        if(type!=4&&type!=14&&type!=21)return false
        return remembered(c,id,type,full)
    }
    fun computerRadio(c:Context,id:String,type:Int,initial:String?,verified:String?,
                      synced:Boolean,current:Boolean,child:Boolean):Boolean {
        val records=prefs(c)
        return ReconnectPolicy.computerRadio(records.getBoolean("enabled",true),id,type,
            initial,verified,synced,current,records.getString(id,null),records.getString("paused_"+id,null),child)
    }
    private fun remembered(c:Context,id:String,type:Int,full:String):Boolean {
        val binding="$type:$full"
        val records=prefs(c)
        return records.getString(id,null)==binding && ReconnectPolicy.eligible(
            records.getBoolean("enabled",true),id,binding,records.getString("paused_"+id,null))
    }
    // Per-device file transport only. No input, screen or clipboard grants.
    fun handheldDirect(c:Context,id:String,type:Int,full:String):Boolean {
        if(type!=1 && type!=2)return false
        val records=prefs(c)
        return ReconnectPolicy.fileDirect(records.getBoolean("enabled",true),id,type,full,
            records.getString(id,null),records.getString("paused_"+id,null),
            records.getString(ReconnectPolicy.fileDirectKey(type,id),null))
    }
    fun handheldDirectEnabled(c:Context,target:LanDiscovery.Target,full:String):Boolean {
        revision
        return handheldDirect(c,target.id,target.type,full)
    }
    fun setHandheldDirect(c:Context,target:LanDiscovery.Target,full:String,on:Boolean) {
        val type=target.type
        if((type!=1 && type!=2)||PeerLinks.shareRoute(target)==null||PeerLinks.pinned(target)!=full)return
        val previous=handheldDirect(c,target.id,type,full)
        val key=ReconnectPolicy.fileDirectKey(type,target.id)
        val edit=prefs(c).edit()
        if(on){
            if(!remembered(c,target.id,type,full)||!PcDirect.permitted(c)||!QuickReceive.enabled(c))return
            edit.putString(key,"$type:$full")
        }else edit.remove(key)
        edit.apply()
        revision++
        // The first physical handshake includes Wi-Fi capabilities. A device
        // service refresh alone cannot change that already negotiated field.
        if(on!=previous)TextSync.channels[target.id]?.requestDisconnect()
    }
    fun centerBound(c:Context,target:LanDiscovery.Target,full:String)=
        remembered(c,target.id,target.type,full)
    fun ringAllowed(c:Context,target:LanDiscovery.Target,full:String):Boolean {
        revision
        return centerBound(c,target,full)&&prefs(c).getString("ring_"+target.id,null)=="${target.type}:$full"
    }
    fun setRing(c:Context,target:LanDiscovery.Target,full:String,on:Boolean){
        if(PeerLinks.pinned(target)!=full || !centerBound(c,target,full))return
        if(on&&!FindPad.available(c))return
        val edit=prefs(c).edit()
        if(on)edit.putString("ring_"+target.id,"${target.type}:$full")
        else edit.remove("ring_"+target.id).remove("alarm_"+target.id)
        edit.apply()
        revision++
        if(!on)FindPad.release(target)
    }
    fun alarmAllowed(c:Context,target:LanDiscovery.Target,full:String):Boolean =
        ringAllowed(c,target,full)&&prefs(c).getString("alarm_"+target.id,null)=="${target.type}:$full"
    fun setAlarm(c:Context,target:LanDiscovery.Target,full:String,on:Boolean){
        if(PeerLinks.pinned(target)!=full||!ringAllowed(c,target,full))return
        val edit=prefs(c).edit()
        if(on)edit.putString("alarm_"+target.id,"${target.type}:$full") else edit.remove("alarm_"+target.id)
        edit.apply()
        revision++
        FindPad.release(target)
    }
    private fun android.content.SharedPreferences.Editor.removePeerGrants(id:String) =
        remove(ReconnectPolicy.fileDirectKey(1,id)).remove(ReconnectPolicy.fileDirectKey(2,id)).remove("ring_"+id).remove("alarm_"+id)
    fun enabled(c: Context): Boolean {
        revision
        return prefs(c).getBoolean("enabled",true)
    }
    fun entries(c: Context): Map<String,String> {
        revision
        val records = prefs(c).all
        return records.keys.filter { it.matches(Regex("[0-9A-F]{8}")) }
            .mapNotNull { id ->
                val binding = records[id] as? String ?: return@mapNotNull null
                if (!ReconnectPolicy.valid(id,binding)) null
                else id to binding
            }.toMap()
    }
    fun paused(c:Context,id:String,binding:String):Boolean {
        revision
        return ReconnectPolicy.paused(id,binding,prefs(c).getString("paused_"+id,null))
    }
    fun automatic(c:Context):Map<String,String> {
        val on=enabled(c)
        val records=prefs(c)
        return entries(c).filter { (id,binding) ->
            ReconnectPolicy.eligible(on,id,binding,records.getString("paused_"+id,null))
        }
    }
    // Never save a previous endpoint or session grant. Restore always rediscovers.
    fun setPaused(c:Context,id:String,binding:String,pause:Boolean):Boolean {
        if(entries(c)[id]!=binding || !enabled(c))return false
        val edit=prefs(c).edit()
        if(pause)edit.putString("paused_"+id,binding).remove("pad_keys_"+id).remove("keys_lan_"+id).removePeerGrants(id) else edit.remove("paused_"+id)
        edit.apply()
        revision++
        if(pause)PeerLinks.stopOne(c,id) else restore(c)
        return true
    }
    fun alias(c: Context,id: String): String = prefs(c).getString("label_"+id,null) ?: "已验证设备"
    fun remember(c: Context,target: LanDiscovery.Target,fullId: String) {
        if (!enabled(c) || !fullId.startsWith(target.id) || fullId.length != 64) return
        val binding=target.type.toString()+":"+fullId
        val change=prefs(c).getString(target.id,null)!=binding
        prefs(c).edit().apply{if(change)remove("pad_keys_"+target.id).remove("keys_lan_"+target.id).removePeerGrants(target.id)}.putString(target.id,binding)
            .putString("label_"+target.id,target.name).apply()
        revision++
    }
    // The policy is opt-in per certified computer. It never stores an input
    // session, an address, a request ticket or a process handle.
    fun keyboardAllowed(c:Context,target:LanDiscovery.Target,full:String):Boolean{
        revision
        return rememberedComputer(c,target.id,target.type,full) && showPcActions(c,target.id,full) &&
            prefs(c).getString("pad_keys_"+target.id,null)=="${target.type}:$full"
    }
    fun keyboard(c:Context,target:LanDiscovery.Target,full:String,on:Boolean){
        if(PeerLinks.route(target)==null||PeerLinks.pinned(target)!=full)return
        val edit=prefs(c).edit()
        if(on){
            if(!rememberedComputer(c,target.id,target.type,full)||!showPcActions(c,target.id,full))return
            edit.putString("pad_keys_"+target.id,"${target.type}:$full")
        }else edit.remove("pad_keys_"+target.id).remove("keys_lan_"+target.id)
        edit.apply()
        revision++
        if(!on&&GlobalKeyboard.current?.peer===target)GlobalKeyboard.stop()
        GlobalKeyboard.refresh?.invoke()
    }
    fun preferLan(c:Context,target:LanDiscovery.Target,full:String):Boolean =
        keyboardAllowed(c,target,full)&&prefs(c).getString("keys_lan_"+target.id,null)==full
    fun setPreferLan(c:Context,target:LanDiscovery.Target,full:String,lan:Boolean){
        if(PeerLinks.route(target)==null||PeerLinks.pinned(target)!=full||!keyboardAllowed(c,target,full))return
        val edit=prefs(c).edit()
        if(lan)edit.putString("keys_lan_"+target.id,full) else edit.remove("keys_lan_"+target.id)
        edit.apply()
        revision++
    }
    // The switch controls presence only.
    fun showPcActions(c:Context,id:String,full:String):Boolean{
        revision
        return prefs(c).getString("hidden_actions_"+id,null)!=full
    }
    fun setPcActions(c:Context,id:String,full:String,on:Boolean){
        val edit=prefs(c).edit()
        if(on)edit.remove("hidden_actions_"+id) else edit.putString("hidden_actions_"+id,full).remove("pad_keys_"+id).remove("keys_lan_"+id)
        edit.apply()
        revision++
    }
    // A separate, explicit subscription to *new file notices only*. The
    // binding includes device type and certified full ID, not the short alias.
    fun fileReminders(c:Context, id:String, binding:String):Boolean {
        revision
        return enabled(c) && prefs(c).getString(id,null)==binding &&
            prefs(c).getString("notify_files_"+id,null)==binding
    }
    fun setFileReminders(c:Context,id:String,binding:String,on:Boolean):Boolean {
        if(on && (!enabled(c) || entries(c)[id]!=binding))return false
        val edit=prefs(c).edit()
        if(on)edit.putString("notify_files_"+id,binding) else edit.remove("notify_files_"+id)
        edit.apply()
        revision++
        return true
    }
    fun favorite(c:Context,id:String,binding:String):Boolean {
        revision
        return prefs(c).getString("favorite_"+id,null)==binding
    }
    fun toggleFavorite(c:Context,id:String,binding:String) {
        if(entries(c)[id]!=binding)return
        val edit=prefs(c).edit()
        if(favorite(c,id,binding))edit.remove("favorite_"+id)
        else edit.putString("favorite_"+id,binding)
        edit.apply()
        revision++
    }
    fun forget(c: Context,id: String) {
        prefs(c).edit().remove(id).remove("paused_"+id).remove("favorite_"+id).remove("label_"+id).remove("notify_files_"+id).remove("hidden_actions_"+id).remove("pad_keys_"+id).remove("keys_lan_"+id).removePeerGrants(id).apply()
        revision++
    }
    fun forgetAll(c: Context) {
        val on = enabled(c)
        prefs(c).edit().clear().putBoolean("enabled",on).apply()
        revision++
    }
    fun toggle(c: Context) {
        val on = !enabled(c)
        prefs(c).edit().putBoolean("enabled",on).apply()
        revision++
        if (on) restore(c)
        else PeerLinks.stopAll(c)
    }
    fun restore(c: Context) {
        if (!c.getSystemService(UserManager::class.java).isUserUnlocked ||
            c.needsLan() || automatic(c).isEmpty()) return
        runCatching { c.startForegroundService(Intent(c,PeerLinkService::class.java)
            .setAction("local.tabletshare.RESTORE")) }
    }
}

class AutoLinkReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) AutoLinks.restore(c)
    }
}

