# Library Credits

WinNative is built on open-source libraries.
This project is distributed under the **GNU General Public License v3.0** (see [LICENSE](LICENSE)).
In compliance with the GPL and the other licenses below, the corresponding source code
for every GPL/copyleft component is available from the upstream projects linked here,
and their copyright and license notices are preserved.

## Audio

The DirectAudio audio driver is a native Wine → Android AAudio mmdevapi driver by
**The412Banner**. WinNative ships his release binaries **unmodified**; checksums, the source
offer and the verbatim license files are in `app/src/main/assets/directaudio/`.

| Component | Role | License | Source |
| --- | --- | --- | --- |
| DirectAudio | Wine → Android AAudio audio driver, incl. microphone capture | LGPL-2.1-or-later | https://github.com/The412Banner/directaudio |

## Frame generation

WinNative has two frame generation engines.

### LSFG

LSFG is a port of the Lossless Scaling compute chain to Vulkan. WinNative did not
port it from scratch: it derives from **Camille LaVey**'s port in the **Eden Emulator Project**,
which in turn derives from **lsfg-vk**. Both are GPL-3.0-or-later, and both copyright notices are
preserved in the header of every file that carries their work.

| Component | Role | License | Source |
| --- | --- | --- | --- |
| Camille LaVey (Eden Emulator Project) | The Vulkan frame generation chain WinNative's port is derived from | GPL-3.0-or-later | https://git.eden-emu.dev/eden-emu/eden |
| lsfg-vk | The original Vulkan reimplementation, which the Eden port derives from | GPL-3.0-or-later | https://github.com/PancakeTAS/lsfg-vk |
| DXVK (`dxbc`) | Shader translator, used when only DXBC shaders are available | zlib/libpng | https://github.com/doitsujin/dxvk |

The chain layout, the pyramid stages (`lsfg_mipmaps`, `lsfg_alpha`, `lsfg_beta`, `lsfg_gamma`,
`lsfg_delta`, `lsfg_generate`), the Vulkan resource and barrier helpers (`lsfg_common`), the
generation pacer (`lsfg_pacer`) and shader module loading (`lsfg_shaders`) all come from that
lineage. WinNative's own additions are shader extraction from an installed copy of Lossless
Scaling (`lsfg_dll`), DXBC translation (`lsfg_dxbc`), the JNI surface (`lsfg_jni`), driver
probing (`lsfg_probe`) and compositor integration (`vkr_lsfg`).

The frame generation shaders themselves are **not** redistributed. They are read at runtime from
the user's own Lossless Scaling installation, which they must own separately on Steam.

### WFG

**WFG** (WinNative/Winlator Frame Generator) is the second engine, written for WinNative by
**qwertypower** (DEVAR Entertainment LLC) and licensed under the **MIT** license — see
[`app/src/main/cpp/wfg/LICENSE`](app/src/main/cpp/wfg/LICENSE). It is a Vulkan compute
implementation of two published optical-flow methods plus the frame interpolation built on them,
and ships with the APK: nothing is read from anywhere else. The compositor code that calls it is
part of WinNative and stays GPL-3.0.

| Component | Role | License | Source |
| --- | --- | --- | --- |
| WFG (qwertypower, DEVAR Entertainment LLC) | Hybrid Farneback/DIS optical flow, occlusion handling, interpolation and pacing (`app/src/main/cpp/wfg`) | MIT | this repository |
| OpenCV (`DISOpticalFlow`, `calcOpticalFlowFarneback`) | Reference implementations WFG follows for DIS and Farneback | Apache-2.0 | https://github.com/opencv/opencv |
| Dense Inverse Search (Kroeger et al., ECCV 2016) | The DIS algorithm; no code from the authors' OF_DIS (GPL-3.0) is used | — | https://github.com/tikroeger/OF_DIS |

## Supporting libraries

| Component | Role | License | Source |
| --- | --- | --- | --- |
| Oboe | Audio output | Apache-2.0 | https://github.com/google/oboe |
| Snapdragon Game Super Resolution (SGSR) | Upscaling shader | BSD-3-Clause | https://github.com/quic/snapdragon-gsr |
| Winlator | Windows-on-Android base this project forks | GPL-3.0 | https://github.com/brunodev85/winlator |

## Controller support

Steam Controller support and the visual controller test / binding screen were written by
**The412Banner** for **Bannerlator** and ported into WinNative. SDL3 is
built with an isolated Java/JNI namespace and Bluetooth transport fixes under
`vendor/maven/org/libsdl/android/SDL3/`; the source pin, patch and rebuild script are in
`tools/sdl/`. It is only used to read Valve
HIDAPI devices; every other controller keeps WinNative's normal Android input path.

| Component | Role | License | Source |
| --- | --- | --- | --- |
| Bannerlator | Steam Controller backend, pad artwork and the controller test / visual binder this port is derived from | GPL-3.0 | https://github.com/The412Banner/Bannerlator |
| SDL3 3.4.16 (WinNative Steam Controller build) | HIDAPI Steam Controller drivers | Zlib | https://github.com/libsdl-org/SDL |

## Source availability

WinNative is released under the GPL-3.0. As required by that license, the complete
corresponding source for every copyleft component is obtainable from the repositories
linked in this document, and the bundled license texts are retained in the source tree
of the repository that builds each component.