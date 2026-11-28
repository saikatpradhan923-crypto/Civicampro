package com.civiprocam.xiaomi14civi.ui

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.civiprocam.xiaomi14civi.model.*

private val LeicaRed = Color(0xFFE1251B)
private val HudBg = Color(0xAA0D0D10)
private val AccentGold = Color(0xFFFFC107)

@Composable
fun CameraScreen(viewModel: CameraViewModel) {
    val state by viewModel.uiState.collectAsState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // Live OpenGL Camera Viewfinder
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            viewModel.onPreviewSurfaceReady(holder.surface, width.coerceAtLeast(1080), height.coerceAtLeast(1920))
                        }
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
                        override fun surfaceDestroyed(holder: SurfaceHolder) {}
                    })
                }
            }
        )

        // Top Telemetry Bar (Resolution, OIS+EIS, Dynamic Range, Color Science)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(HudBg)
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                HudPill(text = state.activeResolutionFpsBadge, accent = AccentGold)
                HudPill(
                    text = state.stabilizationBadge,
                    accent = if (state.proState.dualOisEisEnabled) Color(0xFF4ADE80) else Color.Gray,
                    onClick = { viewModel.updateProState { it.copy(dualOisEisEnabled = !it.dualOisEisEnabled) } }
                )
                HudPill(text = state.activeDynamicRangeLabel, accent = Color(0xFF38BDF8))
                if (state.isRecording) {
                    val mins = state.recordingSeconds / 60
                    val secs = state.recordingSeconds % 60
                    HudPill(text = "● %02d:%02d".format(mins, secs), accent = LeicaRed)
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Color Science / Dolby Vision / 10-bit LOG Strip
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ColorProfile.entries.forEach { profile ->
                    val selected = state.colorProfile == profile
                    Text(
                        text = profile.label,
                        color = if (selected) Color.Black else Color.White,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) AccentGold else Color(0x55FFFFFF))
                            .clickable { viewModel.selectColorProfile(profile) }
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // Bottom Controls Dock
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(HudBg)
                .navigationBarsPadding()
                .padding(bottom = 14.dp, top = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Mode-Specific Pro / Astro / Master-Lens / Cinema Controls
            when (state.mode) {
                CaptureMode.PRO_VIDEO, CaptureMode.RAW_VIDEO -> ProVideoControlBar(state.proState, viewModel)
                CaptureMode.ASTRO_VIDEO -> AstroControlBar(state.astroConfig, viewModel)
                CaptureMode.MASTER_PORTRAIT -> MasterLensBar(state.masterLens, viewModel)
                CaptureMode.STREET_FASTSHOT -> StreetFocusBar(state.streetFocusZone, viewModel)
                CaptureMode.CINEMA_239 -> CinemaRackFocusBar(viewModel)
                else -> {}
            }

            // All-Sensor Lens Switcher (Works LIVE while recording 4K 60fps!)
            Row(
                modifier = Modifier.padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                state.lenses.forEach { lens ->
                    val active = state.activeLens?.cameraId == lens.cameraId
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (active) AccentGold else Color(0x66000000))
                            .border(1.dp, if (active) Color.White else Color.Gray, CircleShape)
                            .clickable { viewModel.selectLens(lens) }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = lens.label,
                            color = if (active) Color.Black else Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Capture Mode Selector
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                CaptureMode.entries.forEach { mode ->
                    val active = state.mode == mode
                    Text(
                        text = mode.label,
                        color = if (active) AccentGold else Color.LightGray,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.ExtraBold else FontWeight.Medium,
                        modifier = Modifier.clickable { viewModel.selectMode(mode) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Shutter / Record Button
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .border(4.dp, Color.White, CircleShape)
                    .clickable { viewModel.toggleRecordingOrCapture() },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(if (state.isRecording) 30.dp else 56.dp)
                        .clip(if (state.isRecording) RoundedCornerShape(6.dp) else CircleShape)
                        .background(if (state.mode == CaptureMode.PHOTO_HDR_PP) Color.White else LeicaRed)
                )
            }

            state.statusBanner?.let { banner ->
                Text(
                    text = banner,
                    color = Color.LightGray,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun HudPill(text: String, accent: Color, onClick: (() -> Unit)? = null) {
    Text(
        text = text,
        color = accent,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0x55000000))
            .border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

@Composable
private fun ProVideoControlBar(pro: ProManualState, vm: CameraViewModel) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("ISO ${pro.iso}", color = AccentGold, fontSize = 11.sp)
            Text("1/${(1_000_000_000L / pro.shutterNs.coerceAtLeast(1L))}s", color = AccentGold, fontSize = 11.sp)
            Text("WB ${pro.whiteBalanceKelvin}K", color = AccentGold, fontSize = 11.sp)
            Text("${pro.bitrateMbps}Mbps", color = Color.Cyan, fontSize = 11.sp)
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HudPill(
                text = if (pro.focusPeakingEnabled) "PEAKING ON" else "PEAKING OFF",
                accent = if (pro.focusPeakingEnabled) Color.Cyan else Color.Gray,
                onClick = { vm.updateProState { it.copy(focusPeakingEnabled = !it.focusPeakingEnabled) } }
            )
            HudPill(
                text = if (pro.zebraStripesEnabled) "ZEBRA 95%" else "ZEBRA OFF",
                accent = if (pro.zebraStripesEnabled) LeicaRed else Color.Gray,
                onClick = { vm.updateProState { it.copy(zebraStripesEnabled = !it.zebraStripesEnabled) } }
            )
            HudPill(
                text = if (pro.manualExposureEnabled) "MANUAL AE" else "AUTO AE",
                accent = AccentGold,
                onClick = { vm.updateProState { it.copy(manualExposureEnabled = !it.manualExposureEnabled) } }
            )
        }
        Slider(
            value = pro.iso.toFloat(),
            onValueChange = { v -> vm.updateProState { it.copy(manualExposureEnabled = true, iso = v.toInt()) } },
            valueRange = 50f..3200f,
            modifier = Modifier.height(28.dp)
        )
    }
}

@Composable
private fun AstroControlBar(astro: AstroConfig, vm: CameraViewModel) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        HudPill(
            text = "STACK ${astro.stackFramesPerOutput}x",
            accent = AccentGold,
            onClick = {
                val next = if (astro.stackFramesPerOutput >= 8) 2 else astro.stackFramesPerOutput * 2
                vm.updateAstroConfig { it.copy(stackFramesPerOutput = next) }
            }
        )
        HudPill(
            text = if (astro.starTrailsEnabled) "STAR TRAILS ON" else "STAR TRAILS OFF",
            accent = if (astro.starTrailsEnabled) Color.Cyan else Color.Gray,
            onClick = { vm.updateAstroConfig { it.copy(starTrailsEnabled = !it.starTrailsEnabled) } }
        )
        HudPill(text = "4K ${astro.outputFps}fps HYPERLAPSE", accent = Color(0xFFA78BFA))
    }
}

@Composable
private fun MasterLensBar(active: MasterLensPreset, vm: CameraViewModel) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        MasterLensPreset.entries.forEach { preset ->
            HudPill(
                text = preset.label,
                accent = if (preset == active) AccentGold else Color.LightGray,
                onClick = { vm.selectMasterLens(preset) }
            )
        }
    }
}

@Composable
private fun StreetFocusBar(active: StreetFocusZone, vm: CameraViewModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StreetFocusZone.entries.forEach { zone ->
            HudPill(
                text = zone.label,
                accent = if (zone == active) AccentGold else Color.LightGray,
                onClick = { vm.selectStreetZone(zone) }
            )
        }
    }
}

@Composable
private fun CinemaRackFocusBar(vm: CameraViewModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        HudPill(text = "2.39:1 ANAMORPHIC", accent = AccentGold)
        HudPill(text = "PULL FOCUS → A", accent = Color.Cyan, onClick = { vm.triggerRackFocus(toB = false) })
        HudPill(text = "PULL FOCUS → B", accent = Color.Cyan, onClick = { vm.triggerRackFocus(toB = true) })
    }
}
