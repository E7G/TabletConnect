// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.Looper
import local.tabletshare.lyra.PcSendRoute

/** Session-specific Android Sharesheet destinations. One writer on the main
 * thread. Keep pinned phone-app shortcuts and other dynamic entries intact. */
internal class ShareTargets {
    private val handler=Handler(Looper.getMainLooper())
    private var pending:Runnable?=null
    private var published:List<String>?=null

    private fun live()=PeerLinks.states.values.mapNotNull { state ->
        if(!state.online)return@mapNotNull null
        val peer=state.target
        val ticket=PeerLinks.shareRoute(peer) ?: return@mapNotNull null
        peer to ticket.shortcut()
    }.sortedBy { it.first.type }.take(4)

    fun refresh(context:Context){
        if(pending!=null || published==live().map { it.second })return
        // Coalesce the burst when several remembered peers come online.
        pending=Runnable {
            pending=null
            val entries=live()
            val ids=entries.map { it.second }
            if(ids==published)return@Runnable
            val service=context.getSystemService(ShortcutManager::class.java)
            runCatching {
                removeOld(service,ids)
                val shortcuts=entries.take(service.maxShortcutCountPerActivity).mapIndexed { rank,(peer,id) ->
                    val label=peer.name.filterNot { it.isISOControl() || Character.getType(it)==Character.FORMAT.toInt() }
                        .trim().take(32).ifBlank { peer.kind }
                    ShortcutInfo.Builder(context,id)
                        .setActivity(ComponentName(context,MainActivity::class.java))
                        .setShortLabel(label)
                        .setLongLabel("小米互传 · "+peer.kind+" · "+label)
                        .setRank(rank)
                        .setCategories(setOf("io.github.e7g.tabletconnect.SHARE_VERIFIED"))
                        .setIcon(Icon.createWithResource(context,when(peer.type){
                            2->R.drawable.share_pad
                            4,14,21->R.drawable.share_pc
                            else->R.drawable.share_phone
                        }))
                        // This ROM also excludes launcher-hidden shortcuts from
                        // Sharesheet. A launcher long press opens the same target,
                        // but starts with an empty picker and no file grants.
                        .setIntent(Intent(context,MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                            .putExtra("tab",0).putExtra(Intent.EXTRA_SHORTCUT_ID,id))
                        .build()
                }
                if(shortcuts.isEmpty()||service.addDynamicShortcuts(shortcuts)){
                    published=ids
                    if(ids.isNotEmpty())android.util.Log.i("TabletShare","active targets="+service.dynamicShortcuts.count { it.id in ids })
                }else retry(context)
            }.onFailure { android.util.Log.i("TabletShare","sharesheet unavailable: "+it.javaClass.simpleName) }
        }.also { handler.postDelayed(it,700) }
    }

    private fun retry(context:Context){
        published=null
        pending=Runnable {pending=null;refresh(context)}.also {handler.postDelayed(it,60000)}
    }

    private fun removeOld(manager:ShortcutManager,keep:List<String>){
        val old=manager.dynamicShortcuts.map { it.id }.filter {
            it.startsWith(PcSendRoute.SHORTCUT_PREFIX) && it !in keep
        }
        if(old.isNotEmpty())manager.removeDynamicShortcuts(old)
    }
    fun clear(context:Context){
        pending?.let {handler.removeCallbacks(it)}
        pending=null
        published=null
        runCatching {removeOld(context.getSystemService(ShortcutManager::class.java),emptyList())}
    }
}
