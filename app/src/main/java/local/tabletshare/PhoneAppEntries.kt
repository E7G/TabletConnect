// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.Context
import local.tabletshare.lyra.DesktopApps
import org.json.JSONArray
import org.json.JSONObject

/** Built-in entries and locally verified presets; opening never waits for a catalog. */
object PhoneAppEntries {
    const val SMS = "com.android.mms"
    const val WECHAT = "com.tencent.mm"
    const val QQ = "com.tencent.mobileqq"
    private val definitions = listOf(Triple(SMS, "短信", "sms"), Triple(WECHAT, "微信", "wechat"), Triple(QQ, "QQ", "qq"))

    const val PREFS = "verified_phone_apps"
    // Only resolve a tile already offered by this installation. Never use an
    // arbitrary package, a component or a label supplied by an Intent.
    fun presetName(context:Context,id:String):String? {
        if(!supports(id)||id=="com.miui.home")return null
        return definitions.firstOrNull{it.first==id}?.second
            ?:custom(context).firstOrNull{it.id==id}?.name
    }
    @JvmStatic fun supports(id: String?): Boolean = id != "local.tabletshare.desktop" && id != null &&
        id.length <= 255 && id.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+"))

    @JvmStatic fun custom(context: Context): List<DesktopApps.App> = runCatching {
        val rows = JSONArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("apps", "[]"))
        val seen = definitions.map { it.first }.toMutableSet()
        buildList {
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val id = row.optString("id")
                val name = row.optString("name").trim()
                val icon = runCatching { android.util.Base64.decode(row.optString("icon"), android.util.Base64.DEFAULT) }.getOrNull()
                if (supports(id) && name.isNotEmpty() && name.length <= 40 && seen.add(id)) add(DesktopApps.App(id, name, icon))
            }
        }
    }.getOrDefault(emptyList())

    @JvmStatic fun validation(context: Context, name: String, id: String): String? = when {
        name.isBlank() -> "请填写应用名称"
        name.length > 40 || name.any { it.isISOControl() } -> "应用名称需为 1–40 个字符，不能换行"
        !supports(id) -> "请填写正确的应用包名，例如 com.example.app"
        definitions.any { it.first == id } || custom(context).any { it.id == id } -> "手机应用列表中已有此应用"
        else -> null
    }

    /** Called only after the remote app has delivered its first frame to a floating window. */
    @JvmStatic fun saveVerified(context: Context, name: String, id: String) {
        require(supports(id) && name.isNotBlank() && name.length <= 40 && name.none { it.isISOControl() })
        if (definitions.any { it.first == id }) return
        val rows = JSONArray()
        custom(context).filter { it.id != id }.forEach { rows.put(JSONObject().put("id", it.id).put("name", it.name).put("icon", android.util.Base64.encodeToString(it.icon, android.util.Base64.NO_WRAP))) }
        rows.put(JSONObject().put("id", id).put("name", name))
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("apps", rows.toString()).commit())
    }

    @JvmStatic fun saveIcon(context: Context, id: String, icon: ByteArray) {
        require(icon.isNotEmpty() && icon.size <= 65536)
        val rows = JSONArray()
        custom(context).forEach { rows.put(JSONObject().put("id", it.id).put("name", it.name)
            .put("icon", android.util.Base64.encodeToString(if (it.id == id) icon else it.icon, android.util.Base64.NO_WRAP))) }
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("apps", rows.toString()).commit())
    }

    // Encode our own vector presets for the launcher and desktop tiles.
    private fun iconBytes(context: Context, resource: Int): ByteArray {
        val icon = requireNotNull(context.getDrawable(resource))
        val image = android.graphics.Bitmap.createBitmap(144, 144, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            icon.setBounds(0, 0, image.width, image.height)
            icon.draw(android.graphics.Canvas(image))
            return java.io.ByteArrayOutputStream().use {
                check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally { image.recycle() }
    }

    fun apps(context: Context): List<DesktopApps.App> = definitions.map { (id, name, icon) ->
        val resource = context.resources.getIdentifier("phone_app_$icon", "drawable", context.packageName)
        DesktopApps.App(id, name, iconBytes(context, resource))
    } + custom(context)

    fun desktop(context: Context): DesktopApps.App {
        val resource = context.resources.getIdentifier("phone_app_desktop", "drawable", context.packageName)
        return DesktopApps.App("local.tabletshare.desktop", "妙享桌面", iconBytes(context, resource))
    }
}
