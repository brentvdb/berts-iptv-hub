package com.berts.iptvhub

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Upcoming broadcasts of the sports you follow (MotoGP, F1, rugby, cricket, tennis, Premier League,
 * Champions League + your own keywords), with the channels showing them. The hub finds them in the
 * TV guide and formats every time in South African time. Works with a TV remote and with touch.
 */
class SportsActivity : Activity(), HubSync.Listener {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var subtitle: TextView
    private lateinit var chips: LinearLayout
    private lateinit var emptyText: TextView
    private lateinit var liveButton: Button
    private lateinit var adapter: SportsAdapter
    private lateinit var list: RecyclerView

    private var data: SportsData? = null
    private var filter = "" // "" = all
    private var liveOnly = false
    private var loading = false
    private var focusedOnce = false
    private val reload = Runnable { load() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        liveOnly = getSharedPreferences("berts-iptv-hub", MODE_PRIVATE).getBoolean("sportsLiveOnly", false)
        setContentView(build())
        load()
    }

    override fun onResume() {
        super.onResume()
        hub.sync.addListener(this)
    }

    override fun onPause() {
        hub.sync.removeListener(this)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---- layout ------------------------------------------------------------------------------

    private fun build(): View {
        val tv = hub.tv
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Neon.BG)
            if (tv) setPadding(dp(32), dp(18), dp(32), dp(14)) else setPadding(dp(14), dp(14), dp(14), dp(8))
        }

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(ImageView(this).apply { setImageResource(R.drawable.ic_launcher) }, LinearLayout.LayoutParams(dp(if (tv) 52 else 40), dp(if (tv) 52 else 40)))
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(glow(label("Sports", if (tv) 26f else 20f, Neon.CYAN, bold = true), Neon.CYAN))
        subtitle = label("Times in South African time (SAST)", 12f, Neon.MUTED)
        titles.addView(subtitle)
        header.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(12) })
        liveButton = neonButton("", Neon.MAGENTA) {
            liveOnly = !liveOnly
            getSharedPreferences("berts-iptv-hub", MODE_PRIVATE).edit().putBoolean("sportsLiveOnly", liveOnly).apply()
            render()
        }
        header.addView(liveButton, wrap(right = 8))
        header.addView(neonButton(if (tv) "Choose sports" else "Choose", Neon.GREEN) { chooseSports() })
        root.addView(header)

        chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        }, full(top = 12))

        emptyText = label("Loading sports from the hub…", 16f, Neon.MUTED).apply { setPadding(dp(6), dp(14), dp(6), dp(14)) }
        root.addView(emptyText)

        adapter = SportsAdapter { e -> pickChannel(e) }
        list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@SportsActivity)
            this.adapter = this@SportsActivity.adapter
            itemAnimator = null
            clipToPadding = false
            setPadding(dp(2), dp(6), dp(2), dp(6))
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(6) })

        root.addView(label(
            (if (tv) "OK: watch  ·  " else "Tap: watch  ·  ") + "Found in your TV guide (provider + public guides) up to 7 days ahead  ·  ${appVersion()}",
            11f, Neon.MUTED
        ).apply { gravity = Gravity.CENTER }, full(top = 4))
        return root
    }

    // ---- data --------------------------------------------------------------------------------

    private fun load() {
        if (loading) return
        loading = true
        Thread {
            val result = runCatching { hub.api.sports() }
            runOnUiThread {
                loading = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { data = it; render() }
                    .onFailure { emptyText.text = it.message ?: "Couldn't load sports from the hub"; emptyText.visibility = View.VISIBLE }
            }
        }.start()
    }

    private fun render() {
        val d = data ?: return
        liveButton.text = if (liveOnly) "Live only: ON" else "Live only: OFF"
        subtitle.text = "Times in South African time · ${d.timezone}"

        // Filter chips: All + each followed sport / keyword that has events.
        val present = d.events.groupBy { it.sport }.mapValues { it.value.first().sportName }
        val chipItems = listOf("" to "All") + present.entries.sortedBy { it.value }.map { it.key to it.value }
        if (filter.isNotEmpty() && chipItems.none { it.first == filter }) filter = ""
        chips.removeAllViews()
        chipItems.forEach { (id, name) ->
            val selected = id == filter
            val chip = neonButton(name, if (selected) Neon.CYAN else Neon.VIOLET) { filter = id; render() }
            if (selected) chip.setTextColor(Neon.CYAN)
            chips.addView(chip, wrap(right = 6))
        }

        val events = d.events.filter { (filter.isEmpty() || it.sport == filter) && (!liveOnly || it.live) }
        adapter.submit(events)
        emptyText.visibility = if (events.isEmpty()) View.VISIBLE else View.GONE
        emptyText.text = when {
            d.sports.none { it.enabled } && d.keywords.isEmpty() -> "You're not following any sports yet - press Choose sports."
            d.events.isEmpty() -> "No upcoming broadcasts found in the TV guide for the sports you follow. " +
                "If a channel has no guide, match it on the hub's Guide matching page (http://<pc>:8090/epg)."
            liveOnly -> "No live broadcasts coming up - turn Live only off to see replays and highlights too."
            else -> "Nothing for this sport in the next 7 days."
        }
        if (hub.tv && !focusedOnce && events.isNotEmpty()) {
            focusedOnce = true
            // First row is a day header; focus the first event under it.
            list.post { (list.findViewHolderForAdapterPosition(1)?.itemView ?: list.getChildAt(1))?.requestFocus() }
        }
    }

    override fun onSportsChanged() {
        handler.removeCallbacks(reload)
        handler.postDelayed(reload, 1_500L)
    }

    // ---- actions -----------------------------------------------------------------------------

    private fun pickChannel(e: SportEvent) {
        if (e.channels.size == 1) {
            play(e.channels[0].id)
            return
        }
        val labels = e.channels.map { (if (it.favorite) "★ " else "") + it.name }.toTypedArray()
        val title = if (e.onNow) "${e.title}\nOn now - pick a channel" else "${e.title}\nStarts ${e.startText} SAST · ${e.day} - pick a channel"
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setItems(labels) { _, which -> play(e.channels[which].id) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun play(streamId: Int) {
        hub.config.lastChannelId = streamId
        if (PlayerActivity.zapList.isEmpty()) PlayerActivity.zapList = hub.library.channels.map { it.id }
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_STREAM_ID, streamId)
                .putExtra(PlayerActivity.EXTRA_JOIN, false)
        )
    }

    private fun chooseSports() {
        val d = data ?: return
        val names = d.sports.map { it.name }.toTypedArray()
        val checked = d.sports.map { it.enabled }.toBooleanArray()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Sports to follow (all TVs)")
            .setMultiChoiceItems(names, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton("Next") { _, _ -> chooseKeywords(d.sports.filterIndexed { i, _ -> checked[i] }.map { it.id }, d) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseKeywords(enabled: List<String>, d: SportsData) {
        val input = EditText(this).apply {
            setText(d.keywords.joinToString(", "))
            hint = "e.g. Springboks, Stormers, Liverpool, Proteas"
            inputType = InputType.TYPE_CLASS_TEXT
            isSingleLine = true
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Your own teams, events or keywords (comma-separated)")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val keywords = input.text.toString().split(',').map { it.trim() }.filter { it.length >= 2 }
                save(enabled, keywords, d.alertMinutes)
            }
            .setNegativeButton("Skip") { _, _ -> save(enabled, d.keywords, d.alertMinutes) }
            .show()
    }

    private fun save(enabled: List<String>, keywords: List<String>, alertMinutes: Int) {
        Toast.makeText(this, "Saving…", Toast.LENGTH_SHORT).show()
        Thread {
            val r = runCatching { hub.api.saveSportsSettings(enabled, keywords, alertMinutes) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                r.onSuccess { Toast.makeText(this, "Saved for all TVs", Toast.LENGTH_SHORT).show(); handler.postDelayed(reload, 2_000L) }
                    .onFailure { Toast.makeText(this, it.message ?: "Couldn't save", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun full(top: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }
    private fun wrap(right: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(right) }
}

/** Day headers + event rows. */
class SportsAdapter(private val onClick: (SportEvent) -> Unit) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed class Row {
        data class Day(val text: String) : Row()
        data class Event(val e: SportEvent) : Row()
    }

    private var rows: List<Row> = emptyList()

    fun submit(events: List<SportEvent>) {
        val out = ArrayList<Row>()
        var day = ""
        events.forEach { e ->
            if (e.day != day) { day = e.day; out.add(Row.Day(day)) }
            out.add(Row.Event(e))
        }
        rows = out
        notifyDataSetChanged()
    }

    override fun getItemCount() = rows.size
    override fun getItemViewType(position: Int) = if (rows[position] is Row.Day) 0 else 1

    private class DayVH(val text: TextView) : RecyclerView.ViewHolder(text)
    private class EventVH(
        val root: LinearLayout, val time: TextView, val badge: TextView,
        val sport: TextView, val title: TextView, val channels: TextView,
    ) : RecyclerView.ViewHolder(root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        if (viewType == 0) {
            val t = ctx.glow(ctx.label("", 16f, Neon.TEXT, bold = true), Neon.MAGENTA, 6).apply {
                setPadding(ctx.dp(4), ctx.dp(14), ctx.dp(4), ctx.dp(6))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            return DayVH(t)
        }
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(12), ctx.dp(10), ctx.dp(12), ctx.dp(10))
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(6) }
        }
        ctx.neonFocusable(root, Neon.FOCUS, 10, Neon.PANEL, scale = false)
        val left = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val time = ctx.glow(ctx.label("", 17f, Neon.CYAN, bold = true), Neon.CYAN, 6)
        val badge = ctx.label("", 11f, Neon.MAGENTA, bold = true)
        left.addView(time)
        left.addView(badge)
        val mid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val sport = ctx.label("", 12f, Neon.VIOLET, bold = true)
        val title = ctx.label("", 16f, Neon.TEXT, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        val channels = ctx.label("", 13f, Neon.MUTED).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        mid.addView(sport)
        mid.addView(title)
        mid.addView(channels)
        root.addView(left, LinearLayout.LayoutParams(ctx.dp(86), ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(mid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = ctx.dp(10) })
        return EventVH(root, time, badge, sport, title, channels)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.Day -> { (holder as DayVH).text.text = row.text }
            is Row.Event -> {
                val h = holder as EventVH
                val e = row.e
                h.time.text = e.startText
                h.badge.text = when {
                    e.onNow && e.live -> "● LIVE NOW"
                    e.onNow -> "ON NOW"
                    e.live -> "LIVE"
                    else -> "until ${e.endText}"
                }
                h.badge.setTextColor(if (e.onNow) Neon.GREEN else if (e.live) Neon.MAGENTA else Neon.MUTED)
                h.sport.text = e.sportName.uppercase()
                h.title.text = e.title
                val first = e.channels.first()
                h.channels.text = "📺 " + (if (first.favorite) "★ " else "") + first.name +
                    if (e.channels.size > 1) "  ·  +${e.channels.size - 1} more" else ""
                h.root.setOnClickListener { onClick(e) }
            }
        }
    }
}
