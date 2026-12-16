# 图标形状盘点：矩形图标（2026-12-16）

数据源：`app/src/main/assets/catalog.json`（下架 6 条后共 3,813 条）。口径：`art.icon` 图片实际宽高比偏离 1:1 超过 8% 判为矩形图标；偏离 8% 以内视为取整误差（附表 A）。横幅有无看 `art.banner`。

探测方法：配图缓存 dims + 自托管母本 + 逐个 HTTP Range 读图片头（PNG/JPEG/WebP）。共 3,472 个图标，3,341 个探明尺寸，131 个因 URL 404 / Git LFS 指针无法判定。

## 统计

| 项 | 数量 |
|---|---:|
| 有图标的应用 | 3,472 |
| 探明尺寸 | 3,341 |
| 矩形图标（偏离 >=8%） | 33 |
| 其中有横幅 | 30 |
| 其中无横幅 | 3 |
| 取整误差（偏离 <8% 但非 1:1） | 12 |
| 尺寸无法判定（404 / LFS） | 131 |

## 矩形图标 + 无横幅（3 条，重点）

| id | 名称 | 仓库 | 图标尺寸 | 宽高比 | group | 截图数 |
|---|---|---|---|---|---|---:|
| `gree1d-reappzuku` | ReAppzuku | gree1d/ReAppzuku | 1521x672 | 2.263 | system | 3 |
| `indukto-tvgarden` | TvGarden | Indukto/TvGarden | 320x180 | 1.778 | other | 0 |
| `2fbg-fbgs-streaming` | FBGs Streaming | 2fbg/FBGs-Streaming | 768x512 | 1.500 | video | 0 |

> 这 3 条图标本身就是横幅比例（16:9 / 3:2），且没有 `art.banner`——要么把这张图当横幅补上，要么另找方形图标。

## 全部矩形图标（33 条）

| id | 名称 | 宽高比 | 图标尺寸 | 有横幅 | group |
|---|---|---:|---|---|---|
| `techgenius1-tvos-launcher` | tvOS Launcher | 5.045 | 4374x867 | 是 | desktop |
| `petrobot-admin-hume-launcher` | Hume Launcher | 5.045 | 4374x867 | 是 | desktop |
| `vortxtv-vortx` | VortX | 4.000 | 1600x400 | 是 | video |
| `slartus-4pdaclient-plus` | 4pdaClient plus | 3.600 | 198x55 | 是 | social |
| `openh1-goath1` | Goath1 | 3.556 | 1280x360 | 是 | games |
| `kathoc-replaynes` | ReplayNES | 3.556 | 1280x360 | 是 | games |
| `kathoc-replayarcade` | ReplayArcade | 3.556 | 1280x360 | 是 | games |
| `ahxn00-owntv` | OwnTV | 3.087 | 355x115 | 是 | video |
| `trenntl-sportiotv` | SportioTV | 3.087 | 355x115 | 是 | video |
| `swensi17-skmate-iptv` | Skmate iptv | 3.087 | 355x115 | 是 | video |
| `carlosglcn-owntv-fanart` | OwnTV Fanart | 3.087 | 355x115 | 是 | video |
| `damonstac-pow-tv` | Pow tv | 3.087 | 355x115 | 是 | video |
| `norifm-nori` | nori | 2.414 | 560x232 | 是 | music |
| `gree1d-reappzuku` | ReAppzuku | 2.263 | 1521x672 | **否** | system |
| `liberta09-play` | Play | 2.139 | 1232x576 | 是 | other |
| `gingerbreadfork-lounge` | Lounge | 1.853 | 480x259 | 是 | desktop |
| `darkolacen-tv-app` | Tv app | 1.792 | 1376x768 | 是 | other |
| `kinotvapp-kino-light` | Kino Tv | 1.778 | 480x270 | 是 | video |
| `indukto-tvgarden` | TvGarden | 1.778 | 320x180 | **否** | other |
| `georgeskhouriberlin-66-television` | Television | 1.778 | 320x180 | 是 | video |
| `divarion-d-fervotv` | Fervo TV | 1.778 | 960x540 | 是 | video |
| `robertovetere-entrega-proyecto-grado-superior-universae` | Entrega proyecto grado superior universae | 1.778 | 432x243 | 是 | other |
| `hamauk-kurdish-player` | KOBANI 4K | 1.683 | 1050x624 | 是 | video |
| `morerokk-mhgurecomp` | MHGU Recomp | 1.647 | 962x584 | 是 | games |
| `adamruzick4-playcaption-app` | PlayCaption | 1.584 | 1175x742 | 是 | games |
| `2fbg-fbgs-streaming` | FBGs Streaming | 1.500 | 768x512 | **否** | video |
| `ya-k0v-mmrc-android-player` | MMRC android player | 1.466 | 192x131 | 是 | video |
| `davidggjg-zovex-android` | ZOVEX | 0.684 | 1037x1517 | 是 | other |
| `nazacarp-cine-3-estrellas-app-para-tv` | Cine 3 Estrellas | 0.721 | 282x391 | 是 | other |
| `julianegner-defender-of-egril` | Defender of Egril | 0.724 | 139x192 | 是 | other |
| `gideongeny-yung-music` | YungMusic | 1.219 | 942x773 | 是 | music |
| `ambar-07-openreceiver` | OpenReceiver | 1.216 | 551x453 | 是 | video |
| `shubhra92-streamlift` | StreamLift | 1.083 | 520x480 | 是 | system |

## 附表 A：取整误差，实际近似方形（12 条）

| id | 名称 | 图标尺寸 | 宽高比 | 有横幅 |
|---|---|---|---:|---|
| `roman885-85-slovo-android` | Slovo | 657x611 | 1.075 | 否 |
| `powerpuffpenguin-piwigo` | PiwigoPPG | 137x146 | 0.938 | 是 |
| `beeregg2001-komorebi` | Komorebi | 1000x1059 | 0.944 | 是 |
| `npbruce-valkyrie` | Valkyrie | 724x764 | 0.948 | 是 |
| `wb2024-wbtv` | WBTV | 347x331 | 1.048 | 是 |
| `anasvhora284-input-leaf` | Input Leaf | 185x192 | 0.964 | 是 |
| `disasterxz-iptvmexico` | IPTVMexico | 300x290 | 1.034 | 是 |
| `tfonteyn-sshd4a` | Sshd4a | 523x517 | 1.012 | 否 |
| `gbclient-iptv-updates` | NexusITA-v1.8t | 895x890 | 1.006 | 否 |
| `pedrogm80-tdtflow` | TDTFlow | 192x191 | 1.005 | 是 |
| `moonfin-client-moonfin-core` | Moonfin | 191x192 | 0.995 | 是 |
| `heiher-sockstun` | Sockstun | 571x574 | 0.995 | 否 |

## 附表 B：尺寸无法判定（131 条）

图标 URL 已 404 或指向 Git LFS 指针文本，无法读宽高；可能含矩形但无法确认。其中 16 条为 LFS/符号链接、115 条 HTTP 404。完整清单见 TSV。

| id | 名称 | 仓库 | 有横幅 |
|---|---|---|---|
| `100pangci-noxfold-sync` | Noxfold Sync | 100pangci/Noxfold-Sync | 是 |
| `aabramos-karaoke-night` | Karaoke night | aabramos/karaoke-night | 是 |
| `adix097-freckle` | Freckle | Adix097/Freckle | 否 |
| `admin-xtinex-xtream` | Xtream | admin-xtinex/xtream | 是 |
| `agx-hv-1hpsi` | 1hpsi | agx-hv/1hpsi | 否 |
| `albepal-tvmirror` | TVMirror | albepal/TVMirror | 是 |
| `alijayanet-masjidku` | Masjidku | alijayanet/masjidku | 是 |
| `altdevzm-tamba-iptv-player` | Tamba IPTV | altdevzm/tamba-iptv-player | 否 |
| `androettop-parasync` | Parasync | androettop/parasync | 否 |
| `animetailapp-animetail` | Animetail | Animetailapp/Animetail | 是 |
| `arleckin75-dreamcast-tv` | Dream Cast TV | Arleckin75/dreamcast-tv | 是 |
| `arolus-mediacenter-agent` | MediaCenter TV | arolus/mediacenter-agent | 是 |
| `arxhub-arxhub` | Arxhub | arxhub/arxhub | 否 |
| `asfaraguest-tatap` | Tatap | asfaraguest/tatap | 是 |
| `aslamhadil111201-elio-tv` | ELIO TV | aslamhadil111201/elio-tv | 是 |
| `awaiden-awagram` | Awagram | awaiden/awagram | 否 |
| `azheea-supernet` | SuperNET | azheea/superNET | 否 |
| `biafra23-mediaccc` | Chaos TV | biafra23/mediaCCC | 否 |
| `blkmaze-mazze-sports-gemini-tv` | MaZze Sports Gemini TV | Blkmaze/MaZze-Sports-Gemini-TV | 是 |
| `booarkz-cpu-shop-by-boo` | Shop by boo | booarkz-cpu/shop-by-boo | 是 |
| `brody715-boxgirl` | Boxgirl | brody715/boxgirl | 否 |
| `caducosilva-projetos-vovo` | Projetos Vovo | caducosilva/Projetos_Vovo | 是 |
| `chainlist-scratchnote` | Scratchnote | chainlist/scratchnote | 否 |
| `chanhyokpark-roomkit` | RoomKit | chanhyokpark/RoomKit | 否 |
| `chinasoul-bt` | BT | chinasoul/BT | 是 |
| `chorus-mu-chorus-music` | Chorus Music | chorus-mu/Chorus-Music | 是 |
| `dahai9-cloudledger` | CloudLedger | dahai9/CloudLedger | 否 |
| `deeven-seru-anarc` | anarc | Deeven-Seru/anarc | 是 |
| `devjardins-sidespeed` | SideSpeed | DevJardins/SideSpeed | 是 |
| `disclosurez-lumora` | Lumora | disclosurez/Lumora | 是 |
| `dovaalduinn-streampulse` | StreamPulse | dovaalduinn/StreamPulse | 否 |
| `dukangalex-angelamihomo` | Angela Mihomo | dukangalex/AngelaMihomo | 是 |
| `emse-students-canari` | Canari | emse-students/canari | 否 |
| `enadot-yanuka-db` | Yanuka db | enadot/yanuka-db | 否 |
| `enkinvsh-dropweb` | dropweb | enkinvsh/dropweb | 是 |
| `erlmo-shortplay` | 龙龙短剧 | Erlmo/shortplay | 是 |
| `errordrive-hamyra` | Hamyra | errordrive/Hamyra | 否 |
| `esamyo-luxury-tv` | Luxury TV | esamyo/luxury-tv | 是 |
| `evokelektrique-tunnel-forge` | TunnelForge | evokelektrique/tunnel-forge | 否 |
| `felixgoff-rustradar` | RustRadar | felixgoff/RustRadar | 否 |
| … | 其余 91 条见 TSV | | |

## 明细文件

`data/icon-shape-2026-12-16.tsv` 共 176 行，字段：id / name / repo / group / dims / ratio / kind / has_banner / icon_url。
