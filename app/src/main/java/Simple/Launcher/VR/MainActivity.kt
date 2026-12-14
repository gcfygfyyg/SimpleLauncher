package Simple.Launcher.VR

import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.util.concurrent.Executors

data class App(
    val pkg: String, val name: String,
    val system: Boolean, val disabled: Boolean, val hidden: Boolean
)

class MainActivity : Activity() {
    private val loader = Executors.newSingleThreadExecutor()
    private val iconPool = Executors.newFixedThreadPool(3)
    private val icons = LruCache<String, Drawable>(300)
    private var all = listOf<App>()
    private var shown = listOf<App>()
    private var tab = "All"
    private var query = ""
    private var ascending = true
    private var generation = 0
    private val tabs = mutableListOf<Button>()
    private lateinit var status: TextView
    private val adapter = Tiles()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = load()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun box(color: String) = GradientDrawable().apply {
        setColor(Color.parseColor(color))
        cornerRadius = dp(16).toFloat()
    }

    private fun text(size: Float, color: Int = Color.WHITE) = TextView(this).apply {
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun button(label: String, action: (Button) -> Unit) = Button(this).apply {
        text = label
        textSize = 18f
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = box("#2A2F3A")
        minHeight = dp(64)
        setOnClickListener { action(this) }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#101216"))
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        val search = EditText(this).apply {
            hint = "Search name or package"
            textSize = 20f
            setSingleLine()
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    query = s.toString().trim()
                    filter()
                }
            })
        }
        root.addView(search, -1, dp(64))

        val bar = LinearLayout(this)
        fun place(b: Button) = bar.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply {
            setMargins(dp(4), dp(8), dp(4), dp(8))
        })
        for (name in listOf("All", "User", "System", "Hidden", "Disabled")) {
            val b = button(name) { tab = name; filter() }
            tabs.add(b)
            place(b)
        }
        place(button("A-Z") { ascending = !ascending; it.text = if (ascending) "A-Z" else "Z-A"; filter() })
        root.addView(bar)

        status = text(16f, Color.LTGRAY)
        root.addView(status)

        val grid = GridView(this).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = dp(220)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = dp(12)
            verticalSpacing = dp(12)
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> open(shown[pos]) }
            setOnItemLongClickListener { _, _, pos, _ -> appInfo(shown[pos].pkg); true }
        }
        root.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        registerReceiver(receiver, f)
        load()
    }

    override fun onStop() {
        unregisterReceiver(receiver)
        super.onStop()
    }

    override fun onDestroy() {
        loader.shutdownNow()
        iconPool.shutdownNow()
        super.onDestroy()
    }

    private fun load() {
        val mine = ++generation
        if (all.isEmpty()) status.text = "Loading apps..."
        loader.execute {
            try {
                val pm = packageManager
                val visible = HashSet<String>()
                for (cat in listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_INFO, VR)) {
                    val i = Intent(Intent.ACTION_MAIN).addCategory(cat)
                    pm.queryIntentActivities(i, PackageManager.MATCH_DISABLED_COMPONENTS)
                        .forEach { visible.add(it.activityInfo.packageName) }
                }
                val list = pm.getInstalledPackages(PackageManager.MATCH_DISABLED_COMPONENTS).mapNotNull { p ->
                    val ai = p.applicationInfo ?: return@mapNotNull null
                    App(
                        p.packageName, ai.loadLabel(pm).toString(),
                        ai.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                        !ai.enabled, p.packageName !in visible
                    )
                }
                runOnUiThread {
                    if (mine == generation) {
                        all = list
                        icons.evictAll()
                        filter()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Could not load apps: ${e.message}" }
            }
        }
    }

    private fun filter() {
        val result = all.filter {
            val inTab = when (tab) {
                "User" -> !it.system
                "System" -> it.system
                "Hidden" -> it.hidden
                "Disabled" -> it.disabled
                else -> true
            }
            inTab && (it.name.contains(query, true) || it.pkg.contains(query, true))
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        shown = if (ascending) result else result.reversed()
        tabs.forEach { it.background = box(if (it.text == tab) "#3D6BFF" else "#2A2F3A") }
        status.text = "${shown.size} of ${all.size} apps  -  hold a tile for App Info"
        adapter.notifyDataSetChanged()
    }

    private fun open(app: App) {
        if (app.disabled) return fail(app, "This app is disabled. Android will not start it until it is enabled.")
        val pm = packageManager
        val intents = mutableListOf<Intent>()
        pm.getLaunchIntentForPackage(app.pkg)?.let { intents.add(it) }
        val vr = Intent(Intent.ACTION_MAIN).addCategory(VR).setPackage(app.pkg)
        pm.queryIntentActivities(vr, 0).forEach {
            intents.add(Intent(vr).setClassName(app.pkg, it.activityInfo.name))
        }
        var reason = "It has no launch intent and no exported activity this app is allowed to open."
        try {
            pm.getPackageInfo(app.pkg, PackageManager.GET_ACTIVITIES).activities
                ?.filter {
                    it.exported && it.enabled &&
                        (it.permission == null || checkSelfPermission(it.permission) == PackageManager.PERMISSION_GRANTED)
                }
                ?.forEach { intents.add(Intent().setClassName(app.pkg, it.name)) }
        } catch (e: Exception) {
            reason = "Could not read its activities: ${e.message}"
        }
        for (i in intents) {
            try {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (e: Exception) {
                reason = "Android refused to open it: ${e.message}"
            }
        }
        fail(app, reason)
    }

    private fun fail(app: App, reason: String) {
        AlertDialog.Builder(this)
            .setTitle("Can't open ${app.name}")
            .setMessage(reason)
            .setPositiveButton("App Info") { _, _ -> appInfo(app.pkg) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun appInfo(pkg: String) {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
        } catch (e: Exception) {
            Toast.makeText(this, "App Info is not available on this headset", Toast.LENGTH_LONG).show()
        }
    }

    private inner class Tiles : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, old: View?, parent: ViewGroup): View {
            val tile = old as? LinearLayout ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = box("#1C2029")
                setPadding(dp(12), dp(16), dp(12), dp(16))
                addView(ImageView(context), dp(80), dp(80))
                addView(text(20f), -1, -2)
                addView(text(13f, Color.LTGRAY), -1, -2)
                addView(text(14f, Color.parseColor("#8FB0FF")), -1, -2)
            }
            val app = shown[position]
            val image = tile.getChildAt(0) as ImageView
            (tile.getChildAt(1) as TextView).text = app.name
            (tile.getChildAt(2) as TextView).text = app.pkg
            (tile.getChildAt(3) as TextView).text = listOfNotNull(
                if (app.system) "System" else "User",
                if (app.disabled) "Disabled" else null,
                if (app.hidden) "Hidden" else null
            ).joinToString("  |  ")

            image.tag = app.pkg
            val cached = icons.get(app.pkg)
            image.setImageDrawable(cached)
            if (cached == null) iconPool.execute {
                val icon = try {
                    packageManager.getApplicationIcon(app.pkg)
                } catch (e: Exception) {
                    packageManager.defaultActivityIcon
                }
                runOnUiThread {
                    icons.put(app.pkg, icon)
                    if (image.tag == app.pkg) image.setImageDrawable(icon)
                }
            }
            return tile
        }
    }

    companion object {
        const val VR = "com.oculus.intent.category.VR"
    }
}
