package de.timersync.phone

import android.app.Notification
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject

/**
 * Everything about a notification that decides how One UI draws it in the
 * status bar chip and the Now Bar: icons, color, flags, actions with their
 * extras and all extras (Samsung's `android.ongoingActivityNoti.*` included).
 * Used to compare Samsung Clock's own timer notification with ours.
 */
object NotificationDump {
    fun describe(context: Context, packageName: String, n: Notification): JSONObject = JSONObject().apply {
        put("package", packageName)
        put("channel", if (Build.VERSION.SDK_INT >= 26) n.channelId ?: JSONObject.NULL else JSONObject.NULL)
        put("category", n.category ?: JSONObject.NULL)
        put("flags", "0x" + Integer.toHexString(n.flags))
        put("color", String.format("#%08X", n.color))
        put("visibility", n.visibility)
        put("smallIcon", iconName(context, packageName, n.smallIcon))
        put("largeIcon", n.getLargeIcon()?.let { iconName(context, packageName, it) } ?: JSONObject.NULL)
        put("when", n.`when`)
        put("contentView", n.contentView != null)
        put("bigContentView", n.bigContentView != null)
        put("publicVersion", n.publicVersion != null)
        put("actions", JSONArray().apply {
            n.actions.orEmpty().forEach { action ->
                put(JSONObject().apply {
                    put("title", action.title?.toString().orEmpty())
                    put("icon", action.getIcon()?.let { iconName(context, packageName, it) } ?: JSONObject.NULL)
                    if (Build.VERSION.SDK_INT >= 28) put("semanticAction", action.semanticAction)
                    put("extras", bundleToJson(action.extras))
                })
            }
        })
        put("extras", bundleToJson(n.extras))
    }

    fun bundleToJson(bundle: Bundle?): JSONObject {
        val result = JSONObject()
        bundle ?: return result
        bundle.keySet().sorted().forEach { key ->
            @Suppress("DEPRECATION")
            val value = runCatching { bundle.get(key) }.getOrNull()
            runCatching {
                when (value) {
                    null -> result.put(key, JSONObject.NULL)
                    is Bundle -> result.put(key, bundleToJson(value))
                    is CharSequence -> result.put(key, value.toString())
                    is String, is Number, is Boolean -> result.put(key, value)
                    is IntArray -> result.put(key, JSONArray(value.toList()))
                    is LongArray -> result.put(key, JSONArray(value.toList()))
                    is BooleanArray -> result.put(key, JSONArray(value.toList()))
                    is Array<*> -> result.put(key, JSONArray(value.map { it?.toString() }))
                    is Iterable<*> -> result.put(key, JSONArray(value.map { it?.toString() }))
                    is Icon -> result.put(key, "Icon(type=${value.type})")
                    else -> result.put(key, value.javaClass.name)
                }
            }
        }
        return result
    }

    private fun iconName(context: Context, packageName: String, icon: Icon?): Any {
        icon ?: return JSONObject.NULL
        if (icon.type != Icon.TYPE_RESOURCE) return "type=${icon.type}"
        return runCatching {
            val resources = context.createPackageContext(icon.resPackage, 0).resources
            resources.getResourceName(icon.resId)
        }.getOrElse { "res=0x${Integer.toHexString(icon.resId)} ($packageName)" }
    }
}
