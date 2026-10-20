package com.plamemo.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject

/**
 * 鉴赏界面（从开始界面进入，也可以从游戏内顶栏进入）。
 *
 * 六页：
 *   CG 鉴赏   —— PC cgmode 的 89 个组，组内可翻页（185 张）
 *   音楽      —— PC musicmode 的 52 首，点一下播、再点停
 *   影片      —— PC moviemode 的 8 部，ExoPlayer 播放
 *   回想      —— PC replaymode 的 81 条日记；有正文的（6 条结局日记）开阅读器，其余从场景开头重播
 *   日程      —— 69 条日程 + sysflag0 解出的状态
 *   换装      —— 15 套服装的解锁状态（没有立绘资源，只列名字）
 *
 * 数据：assets/gallery_pc.json（tools/make_gallery.js）+ unlocks.json + schedule.json + filelist.json
 */
class GalleryActivity : AppCompatActivity() {
    companion object {
        /** 打开图鉴时指定的页（0 CG / 1 音楽 / 2 影片 / 3 回想 / 4 日程 / 5 换装）。
         *  用静态字段而不是 Intent extras —— 这台模拟器上 extras 经常丢。 */
        var pendingTab = 0
    }
    private val readed = HashSet<String>()
    private lateinit var fl: JSONObject
    private var gp: JSONObject? = null
    private lateinit var body: FrameLayout
    /** 最外层容器（承载全屏覆盖层） */
    private lateinit var hostView: FrameLayout
    private lateinit var title: TextView
    private var playingBgm = ""
    private var sceneT: HashMap<String, Int>? = null

    // 音频（音楽页点播用；和主播放器共用 AudioPlayer）
    private var sIdx: HashMap<String, LongArray>? = null
    private var sCh: java.nio.channels.FileChannel? = null
    private var sBase = 0L

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        fl = JSONObject(assets.open("filelist.json").bufferedReader().use { it.readText() })
        gp = runCatching {
            JSONObject(assets.open("gallery_pc.json").bufferedReader().use { it.readText() })
        }.getOrNull()
        runCatching {
            val u = JSONObject(assets.open("unlocks.json").bufferedReader().use { it.readText() })
            val rd = u.optJSONArray("readedFiles")
            if (rd != null) for (i in 0 until rd.length()) {
                val e = rd.opt(i)
                val name = if (e is JSONObject) e.optString("name", "") else e?.toString() ?: ""
                if (name.isNotEmpty()) readed.add(name.lowercase())
            }
        }.onFailure { android.util.Log.i("Plamemo", "gallery unlocks failed: " + it) }
        for (x in Flow.readed) readed.add(x.lowercase())
        android.util.Log.i("Plamemo", "gallery: readed=" + readed.size + " gp=" + (gp != null))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B0F16.toInt())
        }
        title = TextView(this).apply {
            textSize = 15f
            setTextColor(0xFFF5E7C9.toInt())
            setPadding(28, 18, 28, 10)
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(20, 0, 20, 12)
        }
        fun tab(t: String, f: () -> Unit) {
            bar.addView(TextView(this).apply {
                text = t
                textSize = 15f
                setTextColor(0xFFF5E7C9.toInt())
                setPadding(26, 14, 26, 14)
                setOnClickListener { f() }
            })
        }
        body = FrameLayout(this)
        tab("CG 鉴赏") { showCg() }
        tab("音楽") { showList("bgm") }
        tab("影片") { showList("movie") }
        tab("回想") { showReplay() }
        tab("日程") { showDiary() }
        tab("换装") { showCostume() }
        tab("关闭") { finish() }
        root.addView(title, LinearLayout.LayoutParams(-1, -2))
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))
        root.addView(body, LinearLayout.LayoutParams(-1, -1))
        // 外面再套一层 FrameLayout：全屏覆盖层（CG 查看器）要盖住标题和标签栏
        hostView = FrameLayout(this)
        hostView.addView(root, FrameLayout.LayoutParams(-1, -1))
        setContentView(hostView)
        // 调试：--ei diary 1 直接打开第一篇有正文的日记（截图/回归用，省得用点击去翻列表）
        if (intent?.getIntExtra("diary", 0) == 1) {
            val a = gp?.optJSONArray("replay")
            if (a != null) for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val fl2 = o.optString("file"); val lb = o.optString("label"); val ttl = o.optString("title")
                val lines = diaryLines(fl2, lb)
                if (lines.isNotEmpty()) {
                    showDiaryText(if (ttl.isEmpty()) fl2 + lb else ttl, lines, diaryCover(fl2, lb))
                    return
                }
            }
        }
        // 从开始界面进入时可以指定初始页：0 CG / 1 音楽 / 2 影片 / 3 回想 / 4 日程 / 5 换装
        when (if (pendingTab != 0) pendingTab else intent?.getIntExtra("tab", 0) ?: 0) {
            1 -> showList("bgm")
            2 -> showList("movie")
            3 -> showReplay()
            4 -> showDiary()
            5 -> showCostume()
            else -> showCg()          // EXTRA 面板已在 GL 里，进来直接是请求的那一页
        }
    }

    // ---------------- 通用 ----------------

    private fun names(k: String): List<String> {
        val a = fl.optJSONArray(k) ?: return emptyList()
        return (0 until a.length()).map { a.getString(it) }
    }

    private fun gpArray(k: String): List<String> {
        val a = gp?.optJSONArray(k) ?: return emptyList()
        return (0 until a.length()).map { a.getString(it) }
    }

    private fun unlocked(name: String) = readed.contains(name.lowercase())

    /** 场景键里的非法文件名字符换成下划线（和烘焙工具同一套规则） */
    private fun san(k: String): String {
        val bad = charArrayOf('\\', '/', ':', '*', '?', '"', '<', '>', '|')
        val sb = StringBuilder()
        for (c in k) sb.append(if (c in bad) '_' else c)
        return sb.toString()
    }

    private fun thumb(path: String, sample: Int): Bitmap? = try {
        val o = BitmapFactory.Options()
        o.inSampleSize = sample
        assets.open(path).use { BitmapFactory.decodeStream(it, null, o) }
    } catch (e: Throwable) { null }

    /** rdscene 里的已读文本数（unlocks.json 的 scenes[key].t，键是小写） */
    private fun sceneReadedFirst(key: String): Int {
        if (sceneT == null) {
            val m = HashMap<String, Int>()
            try {
                val u = JSONObject(assets.open("unlocks.json").bufferedReader().use { it.readText() })
                val sc = u.optJSONObject("scenes")
                if (sc != null) for (k in sc.keys()) m[k.lowercase()] = sc.getJSONObject(k).optInt("t", 0)
            } catch (e: Throwable) { }
            sceneT = m
        }
        return sceneT?.get(key.lowercase()) ?: 0
    }

    private fun scheduleStates(): HashMap<String, Int> {
        val m = HashMap<String, Int>()
        try {
            val u = JSONObject(assets.open("unlocks.json").bufferedReader().use { it.readText() })
            val sc = u.optJSONObject("schedule")
            if (sc != null) for (k in sc.keys()) m[k] = sc.optInt(k, 0)
        } catch (e: Throwable) { }
        return m
    }

    private fun stateName(v: Int): String = when (v) {
        0 -> "未开启"; 1 -> "开过没打"; 2 -> "本次新开"; 3 -> "本週目通关"; 5 -> "前週目通关"; 15 -> "初始哨兵"
        else -> "值 " + v
    }

    // ---------------- CG 鉴赏（按 PC 的 89 个组） ----------------

    /**
     * CG 鉴赏：原版是 **3 列 × 3 行 = 9 张一页** 的翻页网格（override.nut:3131 MyCgModeFunction m_colmuns=3 m_rows=3），
     * 不是按组排。这里按原版来：所有 CG 拉平成一串，9 张一页。
     */
    private var cgPage = 0
    private val cgFlat by lazy {
        val out = ArrayList<Pair<String, Int>>()   // (文件名, 所属组)
        val g = gp?.optJSONArray("cg") ?: return@lazy out
        for (i in 0 until g.length()) {
            val o = g.getJSONObject(i)
            val gid = o.optInt("group", i + 1)
            val a = o.optJSONArray("names") ?: continue
            for (k in 0 until a.length()) out.add(a.getString(k) to gid)
        }
        out
    }


    // ---------------- EXTRA 面板（pm_extra_panel，原版 EXTRA 的入口） ----------------
    private var panelDoc: JSONObject? = null
    private val panelPages = HashMap<String, Bitmap?>()

    private fun panelPage(name: String): Bitmap? {
        if (panelPages.containsKey(name)) return panelPages[name]
        val b = runCatching {
            assets.open("webp/motion/pm_extra_panel.psb.m/" + name + "-texture.webp").use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
        panelPages[name] = b
        return b
    }

    /** 任意 motion 图集取一块（同一 motion 的页缓存复用） */
    private val motionPages = HashMap<String, HashMap<String, Bitmap?>>()
    private fun atlasBitmapFrom(motion: String, page: String, u: Int, v: Int, w: Int, h: Int): Bitmap? {
        val cache = motionPages.getOrPut(motion) { HashMap() }
        val src = if (cache.containsKey(page)) cache[page] else {
            val b = runCatching {
                assets.open("webp/motion/" + motion + ".psb.m/" + page + "-texture.webp").use {
                    BitmapFactory.decodeStream(it)
                }
            }.getOrNull()
            cache[page] = b
            b
        } ?: return null
        if (u < 0 || v < 0 || u + w > src.width || v + h > src.height) return null
        return runCatching { Bitmap.createBitmap(src, u, v, w, h) }.getOrNull()
    }

    private fun atlasBitmap(page: String, u: Int, v: Int, w: Int, h: Int): Bitmap? {
        val src = panelPage(page) ?: return null
        if (u < 0 || v < 0 || u + w > src.width || v + h > src.height) return null
        return runCatching { Bitmap.createBitmap(src, u, v, w, h) }.getOrNull()
    }

    // 按钮落点：BG/normal 的 bt_01..bt_04_lay coord (-360,-210/-160/-110/-60) → 屏幕 (120, 62/112/162/212)
    private fun showExtraPanel() {
        body.removeAllViews()
        title.text = "EXTRA"
        if (panelDoc == null) panelDoc = runCatching {
            JSONObject(assets.open("pm_extra_panel.json").bufferedReader().use { it.readText() })
        }.getOrNull()
        val dm = resources.displayMetrics
        val scale = minOf(dm.widthPixels / 960f, (dm.heightPixels - 330).toFloat() / 544f)
        val stage = FrameLayout(this)
        val bg = atlasBitmap("tex#000", 1, 1, 960, 544)
        if (bg != null) {
            val iv = ImageView(this)
            iv.setImageBitmap(bg)
            stage.addView(iv, FrameLayout.LayoutParams((960 * scale).toInt(), (544 * scale).toInt()))
        }
        val rows = ArrayList<Pair<String, () -> Unit>>()
        rows.add("bt_album" to { showCg() })
        rows.add("bt_music" to { showList("bgm") })
        rows.add("bt_movie" to { showList("movie") })
        rows.add("bt_diary" to { showReplay() })
        val dotY = intArrayOf(91, 138, 185, 232)
        rows.forEachIndexed { idx, (name, act) ->
            val row = FrameLayout(this)
            val arr = panelDoc?.optJSONObject("states")?.optJSONArray(name + "_on")
            if (arr != null) for (i in 0 until arr.length()) {
                val p = arr.getJSONArray(i)
                val label = p.optString(10)
                if (label != "backlog_on" && label != "外まる選択" && label != "中丸選択") continue
                val bw = p.getInt(3); val bh = p.getInt(4)
                val bmp = atlasBitmap(p.getString(0), p.getInt(1), p.getInt(2), bw, bh) ?: continue
                val iv = ImageView(this)
                iv.setImageBitmap(bmp)
                val flp = FrameLayout.LayoutParams((bw * scale).toInt(), (bh * scale).toInt())
                // 行容器已经定位到 (0, dotY-14)，这里只放行内偏移
                if (label == "backlog_on") {
                    flp.leftMargin = (62 * scale).toInt()
                    flp.topMargin = ((34 - bh) / 2 * scale).toInt()
                } else {
                    flp.leftMargin = (29 * scale).toInt()
                    flp.topMargin = ((34 - bh) / 2 * scale).toInt()
                }
                row.addView(iv, flp)
            }
            row.setOnClickListener { act() }
            val lp = FrameLayout.LayoutParams((960 * scale).toInt(), (34 * scale).toInt())
            lp.topMargin = ((dotY[idx] - 14) * scale).toInt()
            stage.addView(row, lp)
        }
        // 居中：面板按 16:9 缩放后放中间（原来贴在左上角）
        val holder = FrameLayout(this)
        val slp = FrameLayout.LayoutParams((960 * scale).toInt(), (544 * scale).toInt(), Gravity.CENTER)
        holder.addView(stage, slp)
        body.addView(holder, FrameLayout.LayoutParams(-1, -1))
        body.post {
            android.util.Log.i("Plamemo", "panel sizes: body=" + body.width + "x" + body.height +
                " holder=" + holder.width + "x" + holder.height + " stage=" + stage.width + "x" + stage.height +
                " scale=" + scale + " bg=" + (bg?.width ?: -1) + "x" + (bg?.height ?: -1))
        }
    }
    private fun showCg() {
        body.removeAllViews()
        val all = cgFlat
        if (all.isEmpty()) { title.text = "CG 鉴赏"; return }
        val per = 9
        val pages = (all.size + per - 1) / per
        if (cgPage > pages - 1) cgPage = pages - 1
        if (cgPage < 0) cgPage = 0
        fun openAny(gid: Int) = true
        title.text = "CG 鉴赏　" + all.count { unlocked(it.first) } + " / " + all.size +
            "　第 " + (cgPage + 1) + " / " + pages + " 页"
        // 原版是 16:9 舞台上 3×3；本机屏幕更高更宽，按「剩下的高度」算单元格，保持 16:9 并居中
        val availH = resources.displayMetrics.heightPixels - 470
        val cellH = availH / 3
        val cellW = cellH * 16 / 9
        // 用三层 LinearLayout 自己排（GridView 在这里会出现行叠行，见 cg_grid_ok.png 的错位）
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (row in 0 until 3) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            for (col in 0 until 3) {
                val idx = cgPage * per + row * 3 + col
                if (idx >= all.size) break
                val (name, gid) = all[idx]
                val cell = FrameLayout(this)
                if (unlocked(name)) {
                    val iv = ImageView(this)
                    iv.scaleType = ImageView.ScaleType.CENTER_CROP
                    thumb("webp/image/" + name + ".psb.m/" + name + ".webp", 4)?.let { iv.setImageBitmap(it) }
                    cell.addView(iv, FrameLayout.LayoutParams(-1, -1))
                } else {
                    cell.addView(TextView(this).apply {
                        text = "？"; textSize = 22f; gravity = Gravity.CENTER
                        setTextColor(0xFF5A6272.toInt()); setBackgroundColor(0xFF121722.toInt())
                    }, FrameLayout.LayoutParams(-1, -1))
                }
                cell.isClickable = true
                val openIt = View.OnClickListener {
                    android.util.Log.i("Plamemo", "cg cell click idx=" + idx + " name=" + name)
                    if (!unlocked(name)) android.widget.Toast.makeText(this, "未解锁", android.widget.Toast.LENGTH_SHORT).show()
                    else showCgFull(all.map { it.first }, idx)
                }
                cell.setOnClickListener(openIt)
                // ImageView 会先把触摸吃掉，所以两个都挂（只挂 cell 时实测点不动）
                for (k in 0 until cell.childCount) cell.getChildAt(k).setOnClickListener(openIt)
                val lp = LinearLayout.LayoutParams(cellW, cellH)
                lp.setMargins(2, 2, 2, 2)
                line.addView(cell, lp)
            }
            grid.addView(line, LinearLayout.LayoutParams(-1, cellH + 4))
        }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun navBtn(t: String, on: Boolean, f2: () -> Unit) {
            bar.addView(TextView(this).apply {
                text = t; textSize = 15f; setPadding(40, 16, 40, 16)
                setTextColor(if (on) 0xFFF5E7C9.toInt() else 0xFF54606F.toInt())
                setOnClickListener { if (on) { f2(); showCg() } }
            })
        }
        navBtn("‹ 上一页", cgPage > 0) { cgPage-- }
        navBtn("下一页 ›", cgPage < pages - 1) { cgPage++ }
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(bar, LinearLayout.LayoutParams(-1, -2))
        wrap.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(wrap, FrameLayout.LayoutParams(-1, -1))
    }

    private fun showCgGroups(g: JSONArray) {
        val groups = ArrayList<Pair<Int, List<String>>>()
        for (i in 0 until g.length()) {
            val o = g.getJSONObject(i)
            val ns = ArrayList<String>()
            val a = o.optJSONArray("names")
            if (a != null) for (k in 0 until a.length()) ns.add(a.getString(k))
            if (ns.isNotEmpty()) groups.add(o.optInt("group", i + 1) to ns)
        }
        fun open(ns: List<String>) = ns.any { unlocked(it) }
        title.text = "CG 鉴赏　已解锁 " + groups.count { open(it.second) } + " / " + groups.size + " 组"
        val cellH = (resources.displayMetrics.widthPixels / 5 * 9 / 16)
        val grid = GridView(this)
        grid.numColumns = 5
        grid.setPadding(12, 0, 12, 12)
        grid.adapter = object : BaseAdapter() {
            override fun getCount() = groups.size
            override fun getItem(i: Int) = groups[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, convert: View?, parent: ViewGroup?): View {
                val (_, ns) = groups[i]
                val cell = (convert as? FrameLayout) ?: FrameLayout(this@GalleryActivity)
                cell.layoutParams = android.widget.AbsListView.LayoutParams(-1, cellH)
                cell.removeAllViews()
                if (open(ns)) {
                    val iv = ImageView(this@GalleryActivity)
                    iv.scaleType = ImageView.ScaleType.CENTER_CROP
                    thumb("webp/image/" + ns[0] + ".psb.m/" + ns[0] + ".webp", 6)?.let { iv.setImageBitmap(it) }
                    cell.addView(iv, FrameLayout.LayoutParams(-1, -1))
                } else {
                    cell.addView(TextView(this@GalleryActivity).apply {
                        text = "？"; textSize = 22f; gravity = Gravity.CENTER
                        setTextColor(0xFF5A6272.toInt()); setBackgroundColor(0xFF121722.toInt())
                    }, FrameLayout.LayoutParams(-1, -1))
                }
                return cell
            }
        }
        grid.onItemClickListener = android.widget.AdapterView.OnItemClickListener { _, _, pos, _ ->
            val (gid, ns) = groups[pos]
            if (!open(ns)) android.widget.Toast.makeText(this, "第 " + gid + " 组未解锁", android.widget.Toast.LENGTH_SHORT).show()
            else showCgPage(gid, ns)
        }
        body.addView(grid, FrameLayout.LayoutParams(-1, -1))
    }

    /**
     * CG 全屏查看（对应 override.nut:3737 MyCGViewFunction）。
     * 不用 Dialog —— 两次都栽在「窗口量不出尺寸」；直接铺一层占满 body 的覆盖层，布局天然是全屏。
     * 左 1/3 上一张、右 1/3 下一张、中间退出（原版 A=下一张 / B=退出 / R、L=前后翻）。
     */
    private var cgOverlay: FrameLayout? = null

    private fun showCgFull(names: List<String>, start: Int) {
        closeCgFull()
        var idx = start.coerceIn(0, names.size - 1)
        val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val layer = FrameLayout(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            addView(iv, FrameLayout.LayoutParams(-1, -1))
        }
        fun load(fade: Boolean) {
            val n = names[idx]
            val bmp = thumb("webp/image/" + n + ".psb.m/" + n + ".webp", 1)
            android.util.Log.i("Plamemo", "cg full " + n + " " + (bmp?.let { it.width.toString() + "x" + it.height } ?: "null"))
            iv.setImageBitmap(bmp)
            if (fade) { iv.alpha = 0f; iv.animate().alpha(1f).setDuration(220).start() } else iv.alpha = 1f
        }
        layer.setOnClickListener { }
        layer.setOnTouchListener { v, e ->
            if (e.action == android.view.MotionEvent.ACTION_UP) {
                val w = v.width.toFloat()
                when {
                    e.x < w * 0.33f -> if (idx > 0) { idx--; load(true) }
                    e.x > w * 0.66f -> if (idx < names.size - 1) { idx++; load(true) }
                    else -> closeCgFull()
                }
            }
            true
        }
        hostView.addView(layer, FrameLayout.LayoutParams(-1, -1))
        cgOverlay = layer
        load(false)
    }

    private fun closeCgFull() {
        cgOverlay?.let { hostView.removeView(it) }
        cgOverlay = null
    }

    private fun showCgPage(gid: Int, ns: List<String>) {
        var idx = 0
        val iv = ImageView(this).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER }
        val dlg = AlertDialog.Builder(this).setView(iv)
            .setNeutralButton("‹ 上一张", null)
            .setNegativeButton("下一张 ›", null)
            .setPositiveButton("关闭", null)
            .create()
        fun load() {
            val n = ns[idx]
            thumb("webp/image/" + n + ".psb.m/" + n + ".webp", 1)?.let { iv.setImageBitmap(it) }
            dlg.setTitle("第 " + gid + " 组（" + (idx + 1) + "/" + ns.size + "）")
        }
        fun nav(d: Int) { val k = idx + d; if (k in ns.indices) { idx = k; load() } }
        dlg.setOnShowListener {
            dlg.window?.setLayout(-1, -1)
            dlg.getButton(android.app.AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { nav(-1) }
            dlg.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener { nav(1) }
        }
        load()
        dlg.show()
    }

    // ---------------- 音楽 / 影片 ----------------

    /**
     * 通用分页网格：原版各个 EXTRA 页都是「几列 × 几行」的格子，具体参数在 override.nut 的 My*ModeFunction 里：
     *   CG   MyCgModeFunction     m_colmuns=3 m_rows=3  → 9/页
     *   影片 MyMovieModeFunction  m_colmuns=3 m_rows=3  → 9/页
     *   回想 MyMemoryModeFunction m_columns=7 m_rows=3  → 21/页
     *   音楽 MyMusicModeFunction  m_colmuns=1 m_rows=5  → 竖排滚动 5 行
     */
    private fun pagedGrid(cols: Int, rows: Int, count: Int, page: Int,
                          cellW0: Int = 0, cellH0: Int = 0,
                          fill: (idx: Int, cell: FrameLayout) -> Unit,
                          onClick: (idx: Int) -> Unit): LinearLayout {
        val dm = resources.displayMetrics
        val availH = dm.heightPixels - 470
        // 宽高都别溢出：7 列时按宽度定，3 列时按高度定
        val cellW = if (cellW0 > 0) cellW0 else minOf(dm.widthPixels / cols, (availH / rows) * 16 / 9)
        val cellH = if (cellH0 > 0) cellH0 else cellW * 9 / 16
        val per = cols * rows
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (r in 0 until rows) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            for (c in 0 until cols) {
                val idx = page * per + r * cols + c
                if (idx >= count) break
                val cell = FrameLayout(this)
                fill(idx, cell)
                cell.setOnClickListener { onClick(idx) }
                val lp = LinearLayout.LayoutParams(cellW, cellH)
                lp.setMargins(2, 2, 2, 2)
                line.addView(cell, lp)
            }
            grid.addView(line, LinearLayout.LayoutParams(-1, cellH + 4))
        }
        return grid
    }

    private fun showList(kind: String) {
        body.removeAllViews()
        val list = if (kind == "bgm") gpArray("music").ifEmpty { names("bgm") }.map { it.lowercase() }
                   else gpArray("movie").ifEmpty { names("movie") }
        if (kind == "movie") { showMovieGrid(list); return }
        showMusic(list)
        return
        @Suppress("UNREACHABLE_CODE")
        title.text = ""
        val rows = list.map { n ->
            if (kind == "bgm") (if (n == playingBgm) "▮▮  " + n + "（播放中）" else (if (unlocked(n)) "✓  " else "—  ") + n)
            else "▶  " + n + ".mp4"
        }
        val lv = ListView(this)
        lv.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)
        lv.setOnItemClickListener { _, _, pos, _ ->
            val name = list[pos]
            if (kind == "bgm") { playBgm(name); showList("bgm") } else playMovie(name)
        }
        body.addView(lv, FrameLayout.LayoutParams(-1, -1))
    }


    /** 音楽页的「5 行窗口」：行面板 674×58（pm_extra_music 的 bt_panel @143,243）、滑块 12×54 @474,415 */
    private var musicPage = 0
    private var musicSel = 0

    private fun musicBitmap(state: String, wantLabel: String): Bitmap? = runCatching {
        val doc = JSONObject(assets.open("pm_extra_music.json").bufferedReader().use { it.readText() })
        val arr = doc.optJSONObject("states")?.optJSONArray(state) ?: return@runCatching null
        for (i in 0 until arr.length()) {
            val p = arr.getJSONArray(i)
            if (p.optString(10) == wantLabel) {
                return@runCatching atlasBitmapFrom("pm_extra_music", p.getString(0), p.getInt(1), p.getInt(2), p.getInt(3), p.getInt(4))
            }
        }
        null
    }.getOrNull()

    private fun showMusic(list: List<String>) {
        body.removeAllViews()
        val per = 5
        val pages = (list.size + per - 1) / per
        if (musicPage > pages - 1) musicPage = pages - 1
        title.text = "音楽　" + list.size + " 首　第 " + (musicPage + 1) + " / " + pages + " 页（点一下播，再点停）"
        val dm = resources.displayMetrics
        val scale = minOf(dm.widthPixels / 960f, (dm.heightPixels - 330).toFloat() / 544f)
        val stage = FrameLayout(this)
        val panelBmp = musicBitmap("bt_panel_off", "panel")
        val sliderBmp = musicBitmap("base_slider_slider", "knob")
        for (i in 0 until per) {
            val idx = musicPage * per + i
            if (idx >= list.size) break
            val name = list[idx]
            val rowTop = 243 - 2 * 58 + i * 58
            val cell = FrameLayout(this)
            val sel = i == musicSel
            if (sel && panelBmp != null) {
                val iv = ImageView(this)
                iv.setImageBitmap(panelBmp)
                iv.scaleType = ImageView.ScaleType.FIT_XY
                cell.addView(iv, FrameLayout.LayoutParams((674 * scale).toInt(), (58 * scale).toInt()))
            }
            val playing = name == playingBgm
            cell.addView(TextView(this).apply {
                text = (if (playing) "▮▮ " else "") + (idx + 1).toString() + ". " + name
                textSize = 15f
                setTextColor(if (playing) 0xFFFF9EC4.toInt() else if (unlocked(name)) 0xFFF5E7C9.toInt() else 0xFF6B7686.toInt())
                setPadding(40, 12, 20, 12)
            }, FrameLayout.LayoutParams(-1, -1))
            cell.setOnClickListener {
                musicSel = i
                playBgm(name)
                showMusic(list)
            }
            val lp = FrameLayout.LayoutParams((674 * scale).toInt(), (58 * scale).toInt())
            lp.leftMargin = (143 * scale).toInt()
            lp.topMargin = (rowTop * scale).toInt()
            stage.addView(cell, lp)
        }
        if (sliderBmp != null) {
            val iv = ImageView(this)
            iv.setImageBitmap(sliderBmp)
            val lp = FrameLayout.LayoutParams((12 * scale).toInt(), (54 * scale).toInt())
            lp.leftMargin = (474 * scale).toInt()
            lp.topMargin = (415 * scale).toInt()
            stage.addView(iv, lp)
        }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun nav(t: String, on: Boolean, f4: () -> Unit) {
            bar.addView(TextView(this).apply {
                text = t; textSize = 15f; setPadding(40, 14, 40, 14)
                setTextColor(if (on) 0xFFF5E7C9.toInt() else 0xFF54606F.toInt())
                setOnClickListener { if (on) { f4(); showMusic(list) } }
            })
        }
        nav("‹ 上一页", musicPage > 0) { musicPage--; musicSel = 0 }
        nav("下一页 ›", musicPage < pages - 1) { musicPage++; musicSel = 0 }
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(bar, LinearLayout.LayoutParams(-1, -2))
        val holder = FrameLayout(this)
        holder.addView(stage, FrameLayout.LayoutParams((960 * scale).toInt(), (544 * scale).toInt(), Gravity.CENTER))
        wrap.addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(wrap, FrameLayout.LayoutParams(-1, -1))
    }
    /** 影片鉴赏：原版 MyMovieModeFunction 是 3 列 × 3 行（9/页），不是列表 */
    private var moviePage = 0
    private var movieSel = 0     // 原版总有一格是选中态（聚焦框）

    /** 选中格的聚焦框：pm_extra_movie 的 thumbnail_on 里的 waku_b（234×128，比 212×120 的缩略图大一圈） */
    private fun wakuBitmap(): Bitmap? {
        val doc = runCatching {
            JSONObject(assets.open("pm_extra_movie.json").bufferedReader().use { it.readText() })
        }.getOrNull() ?: return null
        val arr = doc.optJSONObject("states")?.optJSONArray("thumbnail_on") ?: return null
        for (i in 0 until arr.length()) {
            val p = arr.getJSONArray(i)
            if (p.optString(10) == "waku_b") {
                return atlasBitmapFrom("pm_extra_movie", p.getString(0), p.getInt(1), p.getInt(2), p.getInt(3), p.getInt(4))
            }
        }
        return null
    }

    private fun showMovieGrid(list: List<String>) {
        val per = 9
        val pages = (list.size + per - 1) / per
        if (moviePage > pages - 1) moviePage = pages - 1
        title.text = "影片　" + list.size + " 部　第 " + (moviePage + 1) + " / " + pages + " 页"
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun navBtn(t: String, on: Boolean, f2: () -> Unit) {
            bar.addView(TextView(this).apply {
                text = t; textSize = 15f; setPadding(40, 16, 40, 16)
                setTextColor(if (on) 0xFFF5E7C9.toInt() else 0xFF54606F.toInt())
                setOnClickListener { if (on) { f2(); showMovieGrid(list) } }
            })
        }
        navBtn("‹ 上一页", moviePage > 0) { moviePage-- }
        navBtn("下一页 ›", moviePage < pages - 1) { moviePage++ }
        // 原版单个缩略图是 212×120（≈16:9，见 pm_extra_movie 的 thumbnail_on）；按 0,0 让 pagedGrid
        // 用「可用高/3 + 16:9」算，既保持同样比例又保证 3 行装得下（按 212×120 原尺寸放大反而溢出）
        val grid = pagedGrid(3, 3, list.size, moviePage, 0, 0,
            { idx, cell ->
                val sel = idx == movieSel
                if (sel) {
                    // 选中：用原版聚焦框（pm_extra_movie 的 waku_b）当格子背景
                    val wb = wakuBitmap()
                    if (wb != null) {
                        val d = android.graphics.drawable.BitmapDrawable(resources, wb)
                        d.gravity = Gravity.FILL
                        cell.background = d
                    }
                }
                cell.addView(TextView(this).apply {
                    text = "▶\n" + list[idx] + ".mp4"
                    textSize = 16f; gravity = Gravity.CENTER
                    setTextColor(0xFFF5E7C9.toInt())
                    setBackgroundColor(if (sel) 0x00000000 else 0xFF16202E.toInt())
                }, FrameLayout.LayoutParams(-1, -1))
            }
        ) { idx -> movieSel = idx; showMovieGrid(list); playMovie(list[idx]) }
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(bar, LinearLayout.LayoutParams(-1, -2))
        wrap.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(wrap, FrameLayout.LayoutParams(-1, -1))
    }

    private fun ensureSound() {
        if (sIdx != null) return
        val m = HashMap<String, LongArray>()
        val j = JSONObject(assets.open("sound_info.psb.m.json").bufferedReader().use { it.readText() })
        val fi = j.getJSONObject("file_info")
        for (k in fi.keys()) {
            val a = fi.getJSONArray(k)
            m[k.lowercase()] = longArrayOf(a.getLong(0), a.getLong(1))
        }
        val afd = assets.openFd("sound_body.bin")
        sBase = afd.startOffset
        sCh = java.io.FileInputStream(afd.fileDescriptor).channel
        sIdx = m
    }

    private fun playBgm(name: String) {
        if (playingBgm == name) { AudioPlayer.stopBgm(); playingBgm = ""; return }
        playingBgm = name
        Thread {
            try {
                ensureSound()
                val e = sIdx!![name.lowercase()] ?: return@Thread
                val len = e[1].toInt()
                val ch = sCh ?: return@Thread
                val buf = java.nio.ByteBuffer.allocate(len)
                synchronized(this) {
                    ch.position(sBase + e[0])
                    var r = 0
                    while (r < len) { val n = ch.read(buf); if (n <= 0) break; r += n }
                }
                val b = buf.array()
                var ri = -1
                for (i in 0..b.size - 12) if (b[i] == 'R'.code.toByte() && b[i + 1] == 'I'.code.toByte() && b[i + 8] == 'W'.code.toByte()) { ri = i; break }
                if (ri < 0) return@Thread
                val sz = (b[ri + 4].toInt() and 0xFF) or ((b[ri + 5].toInt() and 0xFF) shl 8) or
                        ((b[ri + 6].toInt() and 0xFF) shl 16) or ((b[ri + 7].toInt() and 0xFF) shl 24)
                val total = Math.min(sz + 8, b.size - ri)
                val pcm = Atrac9.decode(b.copyOfRange(ri, ri + total)) ?: return@Thread
                val sr = Atrac9.sampleRate()
                val cn = Atrac9.channels()
                android.util.Log.i("Plamemo", "gallery bgm " + name + " pcm=" + pcm.size + " sr=" + sr + " ch=" + cn)
                runOnUiThread { AudioPlayer.playBgm(pcm, sr, cn) }
            } catch (ex: Throwable) { }
        }.start()
    }

    private fun playMovie(name: String) {
        try {
            val pv = androidx.media3.ui.PlayerView(this)
            val p = androidx.media3.exoplayer.ExoPlayer.Builder(this).build()
            pv.player = p
            p.setMediaItem(androidx.media3.common.MediaItem.fromUri("asset:///movie/" + name + ".mp4"))
            p.prepare()
            p.play()
            AlertDialog.Builder(this).setView(pv)
                .setPositiveButton("关闭", null)
                .setOnDismissListener { p.release() }
                .show()
        } catch (e: Throwable) { android.util.Log.i("Plamemo", "movie fail: " + e) }
    }

    // ---------------- 回想（PC replaymode 的 81 条日记） ----------------

    /** 读一篇日记的正文（烘焙后的场景 JSON；没有正文就返回空表） */
    /** 一次解析同时拿到正文和封面（回想页 81 条，别解析两遍） */
    private fun diaryInfo(file: String, label: String): Pair<List<String>, String> {
        val out = ArrayList<String>()
        var cover = ""
        try {
            val path = "script/" + san(file.lowercase() + "|" + label) + ".json"
            val o = JSONObject(assets.open(path).bufferedReader().use { it.readText() })
            val a = o.optJSONArray("lines") ?: return Pair(out, cover)
            var bg = ""
            for (i in 0 until a.length()) {
                val l = a.getJSONObject(i)
                val t = l.optString("t")
                if (t.isNotEmpty()) {
                    val s = l.optString("s")
                    out.add(if (s.isEmpty()) t else s + "：" + t)
                }
                if (cover.isEmpty()) {
                    val cg = l.optJSONArray("cg")
                    if (cg != null && cg.length() > 0) cover = cg.getString(0)
                }
                if (bg.isEmpty()) {
                    val b = l.optJSONArray("bg")
                    if (b != null && b.length() > 0) bg = b.getString(0)
                }
            }
            if (cover.isEmpty()) cover = bg
        } catch (e: Throwable) { }
        return Pair(out, cover)
    }

    private fun diaryLines(file: String, label: String): List<String> {
        val out = ArrayList<String>()
        try {
            // replaymode 里的文件名是大写（PM_A02_01.txt），烘焙出的脚本名是小写
            val path = "script/" + san(file.lowercase() + "|" + label) + ".json"
            val o = JSONObject(assets.open(path).bufferedReader().use { it.readText() })
            val a = o.optJSONArray("lines") ?: return out
            for (i in 0 until a.length()) {
                val l = a.getJSONObject(i)
                val t = l.optString("t")
                if (t.isEmpty()) continue
                val s = l.optString("s")
                out.add(if (s.isEmpty()) t else s + "：" + t)
            }
        } catch (e: Throwable) { }
        return out
    }

    /** 日记的封面：取第一篇里的第一个 CG，没有就用第一张背景（都在 webp/image 里） */
    private fun diaryCover(file: String, label: String): String {
        try {
            val path = "script/" + san(file.lowercase() + "|" + label) + ".json"
            val o = JSONObject(assets.open(path).bufferedReader().use { it.readText() })
            val a = o.optJSONArray("lines") ?: return ""
            var bg = ""
            for (i in 0 until a.length()) {
                val l = a.getJSONObject(i)
                val cg = l.optJSONArray("cg")
                if (cg != null && cg.length() > 0) return cg.getString(0)
                if (bg.isEmpty()) {
                    val b = l.optJSONArray("bg")
                    if (b != null && b.length() > 0) bg = b.getString(0)
                }
            }
            return bg
        } catch (e: Throwable) { return "" }
    }

    private fun showDiaryText(t: String, lines: List<String>, cover: String = "") {
        val tv = TextView(this).apply {
            text = lines.joinToString("\n\n")
            textSize = 16f
            setTextColor(0xFFEDEFF3.toInt())
            setLineSpacing(8f, 1.15f)
            setPadding(48, 36, 48, 36)
        }
        // 封面和正文一起放进 ScrollView 的内容里：对话框内容高度是 wrap_content，
        // 用 LinearLayout 权重分配剩余高度会算成 0（正文看不见），干脆整体滚动。
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B0F16.toInt())
        }
        // TODO(封面): 曾尝试在正文上方放一张 CG，但对话框里 ScrollView 的高度按内容量，
        // 结果只显示封面、正文被裁在视口外；先只保留正文（已验证可用），封面另找方案。
        content.addView(tv, LinearLayout.LayoutParams(-1, -2))
        // 直接给 ScrollView 一个固定高度（屏幕 78%）：只改 window 尺寸不够，
        // ScrollView 自己会按内容量成「封面高度」，正文被裁在窗口外看不见。
        val svH = (resources.displayMetrics.heightPixels * 0.78f).toInt()
        val sv = android.widget.ScrollView(this).apply {
            addView(content)
            layoutParams = android.view.ViewGroup.LayoutParams(-1, svH)
        }
        val dlg = AlertDialog.Builder(this).setTitle(t).setView(sv).setPositiveButton("关闭", null).create()
        dlg.setOnShowListener {
            // 固定成屏幕高度的 85%：否则对话框按 wrap_content 量，正好等于封面高度，正文被挤到视口外且无法滚动
            dlg.window?.setLayout(-1, (resources.displayMetrics.heightPixels * 0.85f).toInt())
        }
        dlg.show()
    }

    private var replayPage = 0
    private fun showReplay() {
        body.removeAllViews()
        val a = gp?.optJSONArray("replay")
        if (a == null) { title.text = "回想"; return }
        val items = ArrayList<Triple<String, String, String>>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            items.add(Triple(o.optString("title"), o.optString("file"), o.optString("label")))
        }
        val infos = items.map { (_, f2, l) -> diaryInfo(f2, l) }
        val texts = infos.map { it.first }
        val covers = infos.map { it.second }
        val open = items.count { sceneReadedFirst(it.second + "|" + it.third) > 0 }
        title.text = "回想（日记）　可重播 " + open + " / " + items.size + "　有正文 " + texts.count { it.isNotEmpty() }
        // 原版 MyMemoryModeFunction：m_columns = 7、m_rows = 3 → 21 格一页
        val per = 21
        val pages = (items.size + per - 1) / per
        if (replayPage > pages - 1) replayPage = pages - 1
        title.text = "回想（日记）　可重播 " + open + " / " + items.size +
            "　有正文 " + texts.count { it.isNotEmpty() } + "　第 " + (replayPage + 1) + " / " + pages + " 页"
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun navBtn(t: String, on: Boolean, f3: () -> Unit) {
            bar.addView(TextView(this).apply {
                text = t; textSize = 15f; setPadding(40, 14, 40, 14)
                setTextColor(if (on) 0xFFF5E7C9.toInt() else 0xFF54606F.toInt())
                setOnClickListener { if (on) { f3(); showReplay() } }
            })
        }
        navBtn("‹ 上一页", replayPage > 0) { replayPage-- }
        navBtn("下一页 ›", replayPage < pages - 1) { replayPage++ }
        val grid = pagedGrid(7, 3, items.size, replayPage, 0, 0,
            { idx, cell ->
                val (t, f2, l) = items[idx]
                val ok = sceneReadedFirst(f2 + "|" + l) > 0
                val hasT = texts[idx].isNotEmpty()
                // 原版这页是缩略图墙：有 CG/背景就用缩略图，没有才退回标题文字
                val cover = covers[idx]
                if (cover.isNotEmpty() && ok) {
                    val iv = ImageView(this)
                    iv.scaleType = ImageView.ScaleType.CENTER_CROP
                    thumb("webp/image/" + cover + ".psb.m/" + cover + ".webp", 8)?.let { iv.setImageBitmap(it) }
                    cell.addView(iv, FrameLayout.LayoutParams(-1, -1))
                    cell.addView(TextView(this).apply {
                        text = (idx + 1).toString() + (if (hasT) "📖" else "")
                        textSize = 10f
                        setTextColor(0xFFFFF0D0.toInt())
                        setPadding(4, 2, 4, 2)
                        setBackgroundColor(0x88000000.toInt())
                    }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START))
                } else {
                    cell.addView(TextView(this).apply {
                        text = (if (ok) "" else "✕") + (idx + 1).toString() + (if (hasT) "📖" else "") +
                            "\n" + (if (t.isEmpty()) f2.take(8) else t.take(9))
                        textSize = 11f; gravity = Gravity.CENTER
                        setTextColor(if (ok) 0xFFF5E7C9.toInt() else 0xFF54606F.toInt())
                        setBackgroundColor(0xFF16202E.toInt())
                    }, FrameLayout.LayoutParams(-1, -1))
                }
            }
        ) { idx ->
            val (t, f2, l) = items[idx]
            if (texts[idx].isNotEmpty()) {
                showDiaryText(if (t.isEmpty()) f2 + l else t, texts[idx], diaryCover(f2, l))
                return@pagedGrid
            }
            val lbl = if (l.startsWith("*")) l.substring(1) else l
            startActivity(android.content.Intent(this, MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("scn", f2.lowercase()).putExtra("lbl", lbl).putExtra("li", 0).putExtra("notitle", 1))
            finish()
        }
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(bar, LinearLayout.LayoutParams(-1, -2))
        wrap.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(wrap, FrameLayout.LayoutParams(-1, -1))
    }

    // ---------------- 日程（69 条） ----------------

    private fun showDiary() {
        body.removeAllViews()
        val arr = try {
            JSONArray(assets.open("schedule.json").bufferedReader().use { it.readText() })
        } catch (e: Throwable) { JSONArray() }
        val states = scheduleStates()
        val items = (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Triple(o.optString("label"), o.optString("info"), o.optString("label"))
        }
        fun st(label: String) = states[label] ?: 0
        title.text = "日程　已开启 " + items.count { st(it.first) > 0 } + " / " + items.size
        val rows = items.map { (lb, info, _) ->
            (if (st(lb) > 0) "✓  " else "—  ") + lb + "  " + info + "　【" + stateName(st(lb)) + "】"
        }
        val lv = ListView(this)
        lv.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)
        lv.setOnItemClickListener { _, _, pos, _ ->
            val (lb, info, _) = items[pos]
            AlertDialog.Builder(this).setTitle(info)
                .setMessage("日程 " + lb + "\n\n状态：" + stateName(st(lb)))
                .setPositiveButton("关闭", null).show()
        }
        body.addView(lv, FrameLayout.LayoutParams(-1, -1))
    }

    // ---------------- 换装（15 套） ----------------

    private fun showCostume() {
        body.removeAllViews()
        val cs = ('a'..'o').map { "cos_a" + it }
        val bits = BooleanArray(15)
        try {
            val u = JSONObject(assets.open("unlocks.json").bufferedReader().use { it.readText() })
            val a = u.optJSONArray("costume")
            if (a != null) for (i in 0 until minOf(15, a.length())) bits[i] = a.optInt(i, 0) == 1
        } catch (e: Throwable) { }
        title.text = "换装　已解锁 " + bits.count { it } + " / 15"
        val rows = cs.mapIndexed { i, n -> (if (bits[i]) "✓  " else "—  ") + n + (if (i == 0 || i == 3) "（默认）" else "") }
        val lv = ListView(this)
        lv.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)
        lv.setOnItemClickListener { _, _, pos, _ ->
            AlertDialog.Builder(this).setTitle(cs[pos])
                .setMessage(if (bits[pos]) "已解锁" else "未解锁（在对应剧本场景里 unlockCostume 后开启）")
                .setPositiveButton("关闭", null).show()
        }
        body.addView(lv, FrameLayout.LayoutParams(-1, -1))
    }
}
