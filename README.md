# CiviProCam — Pro Camera App for Xiaomi 14 Civi

A complete Android Studio (Kotlin + Jetpack Compose + Camera2 API + OpenGL ES 3.0 + MediaCodec) camera application engineered specifically for the **Xiaomi 14 Civi** (Snapdragon 8s Gen 3 / HyperOS), incorporating pro video workflows and software features inspired by the **Xiaomi 17 Pro Max**, **Google Pixel HDR++**, and **Samsung Astro Hyperlapse**.

## Implemented Features & Xiaomi 14 Civi Hardware/HAL Compatibility

| Feature | Implementation in CiviProCam | Xiaomi 14 Civi Hardware / HyperOS HAL Note |
| :--- | :--- | :--- |
| **4K 60fps on All Sensors** | `MultiLensController.kt` probes all logical & physical camera IDs and requests 3840x2160 @ 60fps. | Main 50MP & 2x 50MP Telephoto support 4K 60fps; 12MP Ultrawide & Dual 32MP Front automatically fall back to 4K 30fps if HyperOS HAL caps them ([Xiaomi India](https://www.mi.com/in/product/xiaomi-14-civi/specs/), [GSMArena](https://www.gsmarena.com/xiaomi_14_civi-review-2740p5.php)). |
| **Switch Lenses While Recording** | `GlVideoPipeline.kt` keeps `MediaCodec` bound to a persistent EGL surface while Camera2 hot-swaps lenses into one continuous MP4. | Works seamlessly across all exposed Camera2 IDs without breaking the MP4 container. |
| **HDR++ (Pixel-Inspired)** | `HdrPlusPlusEngine.kt` merges multi-frame ZSL bursts with ghost rejection + filmic tone mapping. | Open computational HDR pipeline (Google's proprietary Pixel HDR+ binary is closed-source). |
| **RAW Video & Dolby Vision** | `RawVideoRecorder.kt` streams CinemaDNG sequences to UFS 4.0; `HdrVideoRecorder.kt` queries `DynamicRangeProfiles.DOLBY_VISION_10B_HDR_OEM`. | Xiaomi 14 Civi's display supports Dolby Vision playback, but stock camera HAL does not license Dolby Vision encoding; app auto-falls back to **HDR10+ / HLG10 / 10-bit LOG** ([Xiaomi India](https://www.mi.com/in/product/xiaomi-14-civi/specs/)). |
| **Dual OIS + EIS Stabilization** | `Camera2ProEngine.kt` enables `LENS_OPTICAL_STABILIZATION_MODE_ON` + `CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION` simultaneously. | Active on the 50MP Light Fusion 800 main sensor (OIS+EIS); 2x Telephoto & 12MP Ultrawide lack physical OIS hardware and run EIS only ([Camera FV-5](https://www.camerafv5.com/devices/manufacturers/xiaomi/24053py09c_chenfeng_0/)). |
| **Pro Video Mode** | Manual ISO, Shutter Speed (180° rule), Manual Focus + **GLSL Focus Peaking**, **95% Zebra Stripes**, Kelvin WB, 50–200 Mbps HEVC. | Full Camera2 manual control (`ISO 50–3188`, `1/23,805s–1.0s` on 14 Civi). |
| **Astro Videography (Samsung-Style)** | `AstroHyperlapseEngine.kt` stacks consecutive long exposures with optional **Star Trails** lighten accumulation into a 4K 30fps hyperlapse. | Stacks multiple 1.0s HAL exposures to overcome the 14 Civi's 1s third-party Camera2 exposure ceiling. |
| **Xiaomi 17 Pro Max Features** | Leica Authentic/Vibrant/B&W shaders, 10-bit LOG + live Rec.709 preview, Master-Lens presets (23/35/50/75/90mm), Street Fastshot zone focus, Cinema 2.39:1 + smooth Rack Focus A→B. | Hardware-exclusive 17 Pro Max features (2.9" rear secondary screen, 5x optical periscope, 8K30, 4K120) cannot be added via software on 14 Civi ([Wikipedia](https://en.wikipedia.org/wiki/Xiaomi_17_Pro)). |

## How to Build & Install on Your Xiaomi 14 Civi

1. Extract `CiviProCam_Xiaomi14Civi_AndroidProject.zip` and open the `CiviProCam` folder in **Android Studio** (Ladybug / 2024.2+ with JDK 17).
2. Let Gradle sync (requires internet on your PC to download AndroidX & Compose dependencies).
3. On your Xiaomi 14 Civi, enable **Developer Options → USB Debugging** and **Install via USB**.
4. Connect via USB and click **Run ▶** (or build a signed APK via **Build → Generate Signed App Bundle / APK**).
5. *(Optional for Auxiliary Lenses on HyperOS)*: If HyperOS restricts third-party apps from opening physical camera IDs `20`/`21` (UW/Tele), change `applicationId` in `app/build.gradle.kts` to a package name whitelisted by Xiaomi's `persist.vendor.camera.privapp.list` (e.g., standard GCam package names such as `com.samsung.android.scan3d` or `org.codeaurora.snapcam`).
