# vivo Y35（PD2230 / V2230A）Root 方案：Magisk + 内核自动修补

> **状态：已实弹成功。** 刷入后 `pidof magiskd` 有进程、`/debug_ramdisk/magisk -v` →
> `0972f67d-alpha:MAGISK:R`，root 生效。管理器是 `io.github.vvb2060.magisk`
> （Magisk Alpha `0972f67d-alpha`），官方面具 `com.topjohnwu.magisk` 已卸掉。
>
> 本文只讲**root**。Bootloader 解锁见 `PD2230_完整解锁方案.md`，
> 解锁方法论见 `LK栈溢出解锁_通用方法论.md`。
>
> 一句话流程：**官方 `boot.img` → vivo 4 系内核自动修补工具 → 面具修补 → `fastboot flash boot`**。
> 关键只在第二步必须勾上「修补 vivo do_mount_check」，漏了就必然「能开机、Ramdisk 是、但无 root」。

---

## 0. 一句话原理

vivo 在 4.19 内核里加了两道反 root 检查：

1. **反 su**：进程 exec 一个 basename 为 `su` 的文件时直接拒绝（报 `Operation not permitted`）；
2. **反 mount**：`do_mount_check` 拒绝在 `/system` 上做挂载。

Magisk 的 2SI（二阶段 init）注入流程**最后一步**是 `mount_overlay("/")`——把打好补丁的
`init.rc` 顶到 `/system/etc/init/`。第 2 道检查一拦，注入就白做：`magiskd` 永远不会被启动，
面具界面显示「未安装」，但 Ramdisk 显示「是」。把内核里这两处判定改成永不成立（共 7 字节），
Magisk 全流程就走通了，**不需要关 verity、不需要碰 vbmeta、不需要动 ramdisk**。

---

## 1. 前置状态（必须已达）

| 项 | 期望值 |
|---|---|
| bootloader | `fastboot getvar unlocked` → `yes`，`secure` → `no` |
| `ro.boot.verifiedbootstate` | `orange` |
| `flash.locked` | `0` |
| `vbmeta` 分区 | **原厂，不刷、不动**（实测解锁态不拦 AVB 失配） |
| 系统版本 | 与拿来打补丁的 `boot.img` **严格同源**（本文基线 `13.0.23.13.W10` / `eng.compil.20260629.160843`） |

`boot.img` 基线：`PD2230_ZIP/boot.img`，md5 `ecd02106adf3613199de906d153202f9`，
100663296 字节，legacy header **v2**，kernel 14884913（gzip，解压 35573760），page 2048。

**版本不同源 = 偏移全废 = 必须重跑工具，不要照抄本文任何偏移。**

---

## 2. 两处内核补丁（本机实际生效的 7 字节）

解压后的内核线性映射：`VA = 0x40080000 + file_off`。

### 2.1 反 su 检查（工具自动打，无选项）

| 站 | file off | VA | 官方 | 补丁 | 语义 |
|---|---|---|---|---|---|
| #1 | `0x5a75f0` | `0x406275F0` | `3f cd 01 71` (`cmp w9,#0x73 's'`) | `3f dd 00 71` (`cmp w9,#0x37 '7'`) | 函数 `0x5a75cc`：取 basename，判 `'s','u'` + 第三字节为 0（即名字正好 `su`），命中则走拒绝路径 |
| #2 | `0x5a7684` | `0x40627684` | `3f cd 01 71` | `3f dd 00 71` | 另一条路径：先判 `[x8+0x24] == 2`，再判名字前两字节 `'s','u'`，命中后调 `0x625298` |

改法是**把首字符 `'s'` 的立即数换成 `'7'`**，让 `"su"` 判定永不成立；`"7u"` 不存在，无副作用。
两处都要改（只改一处仍有另一条路径拒绝）。

实测印证：未打此补丁时 `/debug_ramdisk/su` 执行报 `Operation not permitted`，正是 #1/#2 的返回。

### 2.2 `do_mount_check`（工具需选「2. 修补」）

vivo 把要拦的路径做成了**混淆串**（XOR key `bdbcbbbab9b8b7`，key 末字节递减 1）：

```
'/system'  0x2f 73 79 73 74 65 6d
  XOR      bd bc bb ba b9 b8 b7
  =        92 cf c2 c9 cd dd da        → 串表里存成 00 92 CF C2 C9 CD DD DA 00
```

| 项 | 值 |
|---|---|
| file off | `0x1a5806d`（解压后内核） |
| VA | `0x41A5806D` |
| 原字节 | `00 92 CF C2 C9 CD DD DA 00` |
| 补丁后 | `00 92 CF C2 C9 CE C0 DB 00` |
| 差异位置 | `0x1a58072 / 0x1a58073 / 0x1a58074`（3 字节） |
| 语义 | 混淆串 `'/system'` → `'/syswxl'`，`do_mount_check` 认不出 `/system`，放行 |

这条补丁出自 **wuxianlin** 的 `build_magisk_vivo`（`patch_vivo_do_mount_check.diff`），
`vivo-4.x-kernel-autopatch` 把它作为可选项内置了。**这是本机 root 的命门。**

> 该串在 5 处出现（`0x18b1f33 / 0x197a186 / 0x19aa973 / 0x1a5806d / 0x1abca26`），
> 但只有 `0x1a5806d` 这一处前后都是 `00`（即 `magiskboot hexpatch` 的 9 字节模式唯一命中点）。
> 手工打补丁时只改这一处即可，与 wuxianlin 的 `hexpatch` 行为一致。

### 2.3 未采用的第三处：「分区挂载」修补

工具里还有一个「是否尝试修补分区挂载」选项（`P3/P4`：`security_sb_mount` 内联共享
`check_flags` 状态门控）。**本机未打**（工具作者也标注部分机型打了会开不了机）。
若之后 Magisk 模块挂载、`/system` 读写出现异常，再考虑重跑工具并把该选项改成 `2`。
它和 `do_mount_check` **不是同一处**，不能互相替代。

---

## 3. 为什么偏偏是 `do_mount_check`（证据链）

Magisk 2SI 在 ramdisk 里的落点：

1. `magiskinit` 顶替 `/init`，`first_stage` → `hijack_init_with_switch_root()`：
   让原 init 做 `switch_root` 之后 `/system/bin/init` 变成 magiskinit；
2. 第二阶段 `second_stage()` → `patch_ro_root()`：建 `/debug_ramdisk/.magisk/rootdir`，
   把 `init.rc` 打补丁抄进去（加 `on post-fs-data → exec u:r:magisk:s0 -- /debug_ramdisk/magisk --post-fs-data` 等 4 条 trigger）；
3. 收尾 **`mount_overlay("/")`**：把 rootdir overlay 顶到 `/`，系统 init 才能读到带 magisk 的 `init.rc`
   → 触发 `post-fs-data` → 启动 `magiskd`。

未打 `do_mount_check` 时的实测（Alpha 版补丁镜像，内核与官方**逐字节相同**）：

| 观察 | 值 | 说明 |
|---|---|---|
| `/debug_ramdisk/.magisk/rootdir` | 存在（drwxr-x---，含 `system/etc/init/hw/`） | 第 2 步成功：rc 已写好 |
| `pidof magiskd` | **空** | 第 3 步失败的直接后果 |
| `/proc/net/unix` magisk socket | 无 | 同上 |
| `magisk -v` | `Cannot connect to daemon: No such file or directory` | 同上 |
| `/debug_ramdisk/su -c id` | `Operation not permitted` | 反 su 检查在拦 |
| 面具界面 | 「未安装」，Ramdisk「是」 | 现象一致 |

结论：**不是 ramdisk 打错了（rootdir 都生成好了），是注入最后一步被内核 mount 检查掐断。**

> 判断时别只看 `/proc/mounts`：注入用的临时 bind 由 `magiskd --post-fs-data` 在 init 解析完
> `init.rc` 后自行撤销，所以**成功开机后也看不到**那些挂载（root 正常的机器上
> `grep overlay /proc/mounts` 同样是 0）。唯一可靠判据是 **`pidof magiskd` 有没有值**。
>
> `/cache/magisk.log` 权限 600，无 root 读不到；无 root 时 `dmesg`/`logcat -b kernel`
> 也被 SELinux 拦，只能靠上面这些间接证据定位。

---

## 4. 实测对照表（同一台机器、同一版本，唯一变量 = 内核补丁）

| 镜像 | kernel vs 原厂 | ramdisk | 结果 |
|---|---|---|---|
| `PD2230_ZIP/boot.img`（原厂） | — | 官方 | 正常开机，无 root |
| `patched-boot.img`（工具默认，只 su） | 4 字节 | 官方 | 开机，无 root |
| `magisk_patched_alpha.img`（Alpha） | **0 字节** | Alpha | 开机，无 root（当时误判为「Magisk 注入未落地」） |
| `patched-boot-do_mount_check.img`（工具 + do_mount_check） | **7 字节** | 官方 | 内核就绪 |
| `magisk_patched_cc8bfd2b47e38fe5.img`（上者 + 面具修补） | **7 字节** | Alpha `0972f67d-alpha` | **有 root** |
| `vivoC_magisk_alpha.img`（手工等价，内核同上） | 7 字节 | Alpha 旧版 | 未刷（内核与上者逐字节相同） |

差异字节位置：`0x5a75f1 0x5a75f2 0x5a7685 0x5a7686`（su）+ `0x1a58072 0x1a58073 0x1a58074`（mount）。

**结论：0 或 4 字节 → 无 root；7 字节 → 有 root。**

管理器版本不是变量：失败那次的 ramdisk 是 Alpha 旧版、这次是 Alpha `0972f67d-alpha`
（`magisk_patched_alpha.img` 的内核与原厂**逐字节相同**，所以它必然失败）。
官方面具打出来的 ramdisk 同理，只要内核带全 7 字节就能起 root。
判断标准只有一条：**内核有没有 `do_mount_check` 补丁**。

---

## 5. 操作流程（三步；每次 OTA 后重做一遍）

### 5.1 取同源官方 `boot.img`

```bash
# 从 OTA 整包（payload.bin / boot.img）里取，或从设备上现存的原厂镜像取
md5sum boot.img   # 期望 = 基线值；不一致就停下对齐版本
```

### 5.2 vivo 4 系内核自动修补工具

仓库：`https://github.com/4accccc/vivo-4.x-kernel-autopatch`（作者 MyAngelAnchorage，
方案 by romanovj）。运行后按下面回答：

| 提示 | 回答 |
|---|---|
| boot.img 完整路径 | 上一步的官方 `boot.img` |
| 输出路径 | 自定，例如 `...\patched-boot-do_mount_check.img` |
| 是否修补 vivo `do_mount_check` | **`2`（修补）** ← 命门 |
| 是否尝试修补分区挂载 | `1`（不修补，除非后面模块挂载异常） |

成功标志（本机实际输出）：

```
内核版本: 4.19.191+
(su) 找到地址 / (su) 找到地址 / (do_mount_check) 找到地址
[SUCCESS] 内核自动修补完成
```

工具自带的警告值得记住：**「部分机型除了内核有限制以外，selinux 也做了一定的限制，
本工具不涉及修改 selinux 的范围」**——本机 SELinux 未造成阻碍。

### 5.3 面具修补这份内核已打补丁的 boot

面具 → 安装 → **选择并修补一个文件** → 选 5.2 的产物 → 得到 `magisk_patched-*.img`
（官方面具、Alpha 版都行；这里补的是 **ramdisk**，内核 7 字节保持不变）。

### 5.4 刷入

```bash
cd /c/Basic/TMP/root_try3/AdbFB
./fastboot.exe flash boot D:/y35_root/root_ok_boot.img
./fastboot.exe reboot
```

只刷 `boot`，**不要刷 `vbmeta`**，**不要加** `--disable-verity --disable-verification`
（`disable-verity` 会改 `vbmeta` flag 并触发 data 重加密风险，且本机根本不需要）。

失败进不了系统时：长按电源 15s 强制关机 → 按住音量减 + 电源键进 fastboot，
刷回原厂 `boot.img`。

---

## 6. 验证（root 是否真的落地）

以下四条都是本机实测到的真实输出（shell 即可，不需要 su）：

```bash
adb shell 'pidof magiskd'                     # 605  ← 有 pid 就是起来了
adb shell 'grep -c magisk /proc/mounts'       # 5    ← magisk tmpfs 视图已挂（/debug_ramdisk、/system/system_ext/bin）
adb shell '/debug_ramdisk/magisk -v'          # 0972f67d-alpha:MAGISK:R  ← 运行中 daemon 的真实版本
adb shell 'su -c id'                          # uid=0(root) ← 首次会被拒：Permission denied
```

`su` 第一次调用返回 `Permission denied` 是**正常的**：需要先在面具「超级用户」里给
`Shell` 授权（设备解锁状态下点弹窗），之后才通。

面具界面应为「已安装」+ 版本号，而不是「未安装」。

注意 `grep -c magisk /system/etc/init/hw/init.rc` **不是**有效判据：注入是运行期 bind，
`magiskd` 起来后会撤掉，开机完成时看这个文件本来就是 0 命中。

---

## 7. 回滚 / OTA

**回滚（随时可用）**：

```bash
./fastboot.exe flash boot PD2230_ZIP/boot.img   # md5 ecd02106adf3613199de906d153202f9
```

**OTA 之前必须先回滚原厂 `boot`**。现在 `boot` 分区里是改过内核的镜像，
增量包对 `boot` 做哈希校验会直接失败。顺序是：

```
刷回原厂 boot → 装 OTA → 用新版本 boot.img 重跑 §5（工具偏移会变，必须重跑，不能照抄）→ 重新 root
```

**已知可用产物（`D:/y35_root/`）**：

| 文件 | md5 | 用途 |
|---|---|---|
| `root_ok_boot.img` | `16b54dcb1023e7b8e6ff3a09fb2b1b29` | 同版本下可直接复刷的成品（Alpha `0972f67d-alpha` 的 ramdisk） |
| `root_ok_kernel_only.img` | `02fa0420a170f2c79ddad78f934ca91a` | 内核已打补丁、ramdisk 仍是官方；换面具版本时从这步重来 |
| `PD2230_ZIP/boot.img` | `ecd02106adf3613199de906d153202f9` | 原厂，回滚基准 |

注意：`root_ok_boot.img` 里的 ramdisk 带面具数据（`.backup/` 等），
**只对同一系统版本有效**；跨版本必须按 §5 重打。中途那些已证伪的镜像
（folk、AVB 探针、Alpha 旧版、手工等价版）已删除。

---

## 8. 踩过的坑

| 坑 | 结论 |
|---|---|
| FolkPatch（folk 补丁 + `KP1158` 载荷） | 补丁结构干净、但**启动失败**；关掉 `vbmeta` 校验（`--disable-verity --disable-verification`）后**仍然失败** → 卡在 kpimg 内核补丁，与 AVB 无关。**作废。** |
| 反复怀疑 AVB / verity | 官方 `boot.img` 只翻 1 字节（`0x6a4`，header padding）→ 正常进系统 36 秒。**解锁态 LK 不校验 AVB 失配**，`vbmeta` 全程保持原厂。 |
| Magisk Alpha 补丁后「Ramdisk 是、但没有 root」 | 不是 Magisk 版本问题，也不是 ramdisk 打错；是内核缺 `do_mount_check` 补丁（见 §3）。 |
| `patched-boot.img` 工具默认产物直接面具修补 | 只打了 su 补丁（4 字节），**必然无 root**。工具里 `do_mount_check` 那个提示必须选 `2`。 |
| 想靠 `dmesg` / `logcat -b kernel` / `/cache/magisk.log` 看失败原因 | 无 root 全被 SELinux 拦（`klogctl EPERM`、`/cache/magisk.log` 600）。只能靠 `/proc/mounts`、`.magisk/rootdir` 是否生成、`/proc/1/cmdline` 这类间接证据判断进度。 |
| 用 `fastboot boot` 临时启动试镜像 | LK 没有这条命令，不支持。 |
| `adb reboot sideload` / EDL / BROM | 全部封死（`secureboot_enable=1`、`vivo_brom_flag=1`、`hw_da_arb_ver=2`），别浪费时间。 |

---

## 9. 换机型（其它 vivo / iQOO 4.x）怎么泛化

1. **工具先跑，别手改**：`vivo-4.x-kernel-autopatch` 是按符号/数据流定位的，
   偏移因版本而异；本机这套偏移只对 `13.0.23.13.W10` 的内核有效。
2. **判断某份 boot 是否已打 `do_mount_check`**（不依赖工具）：解压内核后搜 9 字节模式——

```bash
cd /c/Basic/TMP/root_try3
.venv/Scripts/python.exe -c "
import struct,zlib
d=open('boot.img','rb').read(); ks=struct.unpack_from('<I',d,8)[0]
k=zlib.decompressobj(16+zlib.MAX_WBITS).decompress(d[2048:2048+ks])
print('已打补丁' if k.count(bytes.fromhex('0092CFC2C9CEC0DB00')) else
      ('未打补丁，命中点 %#x' % k.find(bytes.fromhex('0092CFC2C9CDDDDA00'))))
"
```

3. **混淆 key 怎么来**：`key = obf_bytes XOR b'/system'`（7 字节），
   换内核先用已知明文反推 key，再决定把 `/system` 换成什么替身串
   （wuxianlin 用 `/syswxl`，只需保证同长度、且系统里不存在该路径）。
4. **验证同一性**：打完补丁解压内核与原厂对比，差异应恰好
   `4（su）+ 3（mount）= 7` 字节；多出来的字节说明定位错了，**别刷**。
5. 刷机前务必保留原厂 `boot.img`，本机每次试错成本 = 1 次重启，不丢数据。

---

## 附录：本文用到的脚本

| 脚本 | 作用 |
|---|---|
| `build_vivo_c2.py` | 不依赖工具，直接把 `do_mount_check` 补丁打在面具已修补的 boot 上（原地覆盖 kernel 区，长度不变，footer/vbmeta/dtb 逐字节不动） |
| `cmp_boot.py` | 多个 boot 镜像的 kernel/ramdisk 差异对照（§4 那张表就是它出的） |
| `dump_ramdisk.py` | 解析/对比 boot ramdisk 的 cpio 条目 |
| `elfcheck.py` | 判断 ramdisk 里 `/init` 是静态还是动态链接（原厂 init 为静态 ET_EXEC） |

`build_vivo_c2.py` 与本机手工打补丁的等价性已实测：其产物 `vivoC_magisk_alpha.img`
的内核与工具生成的 `patched-boot-do_mount_check.img` **逐字节相同**。
