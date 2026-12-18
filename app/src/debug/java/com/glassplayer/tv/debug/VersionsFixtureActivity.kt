package com.glassplayer.tv.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.SwitchableSource
import com.glassplayer.tv.hub.data.DisplayCaps
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.versions.DeviceInfo
import com.glassplayer.tv.hub.versions.LabelLang
import com.glassplayer.tv.hub.versions.PlayerVersionsList
import com.glassplayer.tv.hub.versions.VersionDisplayCaps
import com.glassplayer.tv.hub.versions.VersionMapper
import com.glassplayer.tv.hub.versions.VersionsEnv
import com.glassplayer.tv.hub.versions.VersionsPanelList
import com.glassplayer.tv.hub.versions.VersionsStyle
import com.glassplayer.tv.hub.versions.VersionsText
import com.glassplayer.tv.hub.versions.rememberVersionsPanel

/** DEBUG ONLY (src/debug): renders the shared Versions panel over a synthetic 500-copy fixture, no network, no sources. */
class VersionsFixtureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val player = intent.getStringExtra("mode") == "player"
        setContent {
            val streams = remember { fixture() }
            Column(Modifier.fillMaxSize().background(Color(0xFF0D1119)).padding(32.dp)) {
                if (player) {
                    val sources = remember(streams) { streams.map(::toSource) }
                    PlayerVersionsList(
                        sources = sources, activeSourceId = sources.first().id, positionMs = { 0L },
                        onSwitchSource = { _, _ -> }, onDone = {}, modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    val env = remember { VersionsEnv(CAPS, DeviceInfo("Generic"), LabelLang.of("en")) }
                    val items = remember(streams) {
                        val ranked = StreamRanker.rank(streams, caps = DisplayCaps(1920, 1080, supportsHdr10 = false, supportsDv = false, supportsHlg = false))
                        VersionMapper.fromRankedList(ranked, CAPS).distinctBy { it.id }
                    }
                    val listState = rememberLazyListState()
                    val panel = rememberVersionsPanel(
                        items = items, env = env, style = VersionsStyle.glass(), listState = listState,
                        onPlay = {}, onOrder = {}
                    )
                    Text(VersionsText.title(env.lang), color = Color.White, fontSize = 18.sp)
                    VersionsPanelList(panel, listState, Modifier.fillMaxWidth().heightIn(max = 560.dp))
                }
            }
        }
    }

    private fun toSource(s: ScraperStream) = SwitchableSource(
        id = s.infoHash,
        label = s.title,
        qualityBadge = listOfNotNull(s.resolution, s.hdrTag).joinToString(" "),
        sizeBadge = "%.1f GB".format((s.sizeBytes ?: 0L) / GB.toDouble()),
        audioBadge = s.audioTag.orEmpty()
    )

    private companion object {
        const val GB = 1024L * 1024L * 1024L
        val CAPS = VersionDisplayCaps(1080, supportsDolbyVision = false, supportsHdr10 = false, supportsHdr10Plus = false, deviceLabel = "Generic")

        /** Dune-like shape, synthetic names: 4K remux 60-90 GB cluster (incl. 86 GB DV), 4K WEB, 1080p, 720p, 10 uncached. */
        fun fixture(): List<ScraperStream> {
            val out = ArrayList<ScraperStream>(500)
            fun add(title: String, res: String, hdr: String?, audio: String?, gb: Double, seeders: Int, i: Int, ar: Boolean = i % 9 == 0) {
                val n = out.size + 1
                val mark = when { i % 7 == 0 -> "[RD+] "; i % 11 == 0 -> "\u23F3 "; else -> "" }
                out += ScraperStream(
                    infoHash = "fx$n", title = "$mark$title-FX$n${if (ar) ".ARA" else ""}", filename = "$title.mkv",
                    sizeBytes = (gb * GB).toLong(), resolution = res, hdrTag = hdr, audioTag = audio,
                    languages = if (ar) listOf("ar") else emptyList(), seeders = seeders
                )
            }
            add("Sample.Film.2160p.REMUX.DV.HDR10.TrueHD.Atmos.7.1", "2160p", "HDR+DV", "TrueHD Atmos", 86.0, 900, 1)
            for (i in 1 until 7) add("Sample.Film.2160p.REMUX.HDR10.TrueHD.Atmos.7.1", "2160p", "HDR10", "TrueHD Atmos", 68.0 + i * 3.0, 900 - i, i + 1)
            for (i in 0 until 60) add("Sample.Film.2160p.REMUX.${if (i % 5 == 0) "DV" else "HDR10"}.TrueHD.7.1", "2160p", if (i % 5 == 0) "DV" else "HDR10", "TrueHD 7.1", 60.0 + (i * 0.5) % 30.0, 300 - i, i + 3)
            val hdr = listOf("HDR10+", "HDR+DV", "HDR10", null)
            for (i in 0 until 80) add("Sample.Film.2160p.WEB-DL.DDP5.1.Atmos", "2160p", hdr[i % 4], "DDP5.1 Atmos", 12.0 + (i % 14), 100 - i, i + 5)
            for (i in 0 until 40) add("Sample.Film.1080p.REMUX.AVC.DTS-HD.MA.5.1", "1080p", null, "DTS-HD MA 5.1", 20.0 + (i % 16), 80 - i, i + 2)
            for (i in 0 until 150) add("Sample.Film.1080p.WEB-DL.DDP5.1.H264", "1080p", null, "DDP5.1", 4.0 + (i % 6) * 0.03 + (i / 50) * 2.0, 60 - i % 40, i + 4)
            for (i in 0 until 40) add("Sample.Film.720p.BluRay.x264.AAC2.0", "720p", null, "AAC 2.0", 1.0 + (i % 5) * 0.4, 20, i + 6)
            for (i in 0 until 113) add("Sample.Film.1080p.BluRay.x265.DD5.1", "1080p", null, "DD5.1", 5.0 + (i % 9) * 0.5, 40 - i % 30, i + 8)
            for (i in 0 until 10) {
                val n = out.size + 1
                out += ScraperStream(
                    infoHash = "fx$n", title = "\u23F3 Sample.Film.1080p.REMUX.AVC.DTS-HD.MA.5.1-FX$n", filename = "x.mkv",
                    sizeBytes = ((50.0 + i * 0.1) * GB).toLong(), resolution = "1080p", hdrTag = null, audioTag = "DTS-HD MA 5.1", seeders = 15
                )
            }
            return out
        }
    }
}
