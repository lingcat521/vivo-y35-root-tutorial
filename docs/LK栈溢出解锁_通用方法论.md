# 从「LK 栈溢出」到通用 Bootloader 解锁方法论

> 来源：酷安《vivo S9e（PD2048）BL 解锁：从抓包到 LK 栈溢出》，在 vivo Y35（PD2230）
> 上完整复现并做了三处必要修正（见 §8）。本文只保留**可迁移的部分**，不含任何具体地址。
>
> 实例化参考：`PD2230_完整解锁方案.md`（同一套方法在 MT6833 上的落地记录）。

---

## 1. 这套方法解决什么问题

锁定状态下，厂商不给解锁接口（或接口要求账号/联网/等待期）。但 **LK（bootloader）本身
就是一个带解析器的网络服务**：它收命令、比对、分发、执行。只要其中某个命令在锁定态
仍然可达，且它的 handler 里有内存破坏点，就能把执行流导向 LK 内部已有的功能代码。

**不需要**：拆机、EDL/BROM、厂商工具、root、内核漏洞。
**需要**：目标固件的 `lk.img`（从官方整包里拿，不是从设备 dump）+ 一次会清空数据的操作。

### 1.1 适用前提（任一不满足就别开始）

- LK 里有可读写的 `seccfg`（或等价的「锁状态」持久化分区）
- LK 里有现成的「把锁状态写成 unlocked」的代码路径（通常就是厂商自己的 `oem unlock` 实现）
- 锁定态下至少一个命令能到达有缺陷的 handler

### 1.2 明确不适用

- 锁状态由 efuse / 熔丝位决定（写分区无效）
- 解锁依赖服务器签名下发（LK 只验签不落盘）
- 只有 preloader/BROM 阶段的漏洞（那是另一类玩法，且常被 `secureboot_enable` 堵死）

---

## 2. 三个必要条件

| # | 条件 | 为什么必须有 | 离线怎么验 |
|---|---|---|---|
| **C1** | 锁定态**能被执行**的 fastboot 命令 | 溢出发生在 handler 里，命令被 dispatcher 拦掉就永远到不了 | 反汇编命令注册表 + dispatcher 放行条件 |
| **C2** | 该 handler 内**无边界拷贝到栈**，且「缓冲起点 → saved LR」距离 ≤ 单包可用字节 | 覆盖返回地址的唯一通道 | handler 头部的 `push`/`sub sp` + `strcpy`/`memcpy` 调用点 |
| **C3** | 镜像内存在**现成代码**，执行一次就把锁状态写成 unlocked（含签名/HMAC 重算） | 自己拼 ROP 不现实；新 seccfg 带签名，必须借 LK 自己的落盘函数 | 搜 `movs r0,#<unlocked值>` + `bl <set_lock_state>` |

**C4（附加预算约束）**

```
可用字节 = 单包上限 − len(命令前缀) − 1(分隔符) − 1(NUL)
必须 ≥ 到 saved LR 的偏移 + 4(gadget 指针)
```

算完这个数字再决定路线。余量 < 4 字节就直接换入口，不要硬凑。

| 机型例子 | 单包 | 前缀 | 可用 | 需要 | 余量 |
|---|---|---|---|---|---|
| PD2048 | 64 | 2 | 61 | 44 | 17 |
| PD2230 | 64 | 13 | 51 | 48 | **3** |

---

## 3. 六步流水线（每步都有验收门）

### A. 固定基线

拿到与设备**完全同源**的 `lk.img`。

- 官方整包里的 `lk.img` + `getvar version-bootloader` 尾部构建戳对齐
- 比对 md5/长度；不匹配 → 所有地址作废

> **重要**：无 root 时你**读不出**设备上的镜像。所以「把设备上的 lk dump 出来比对」这条路
> 在没有临时 root 的机型上不成立。正确做法是反向对齐：**把设备刷成你手上那个包的版本**。
> 整包来自官方 OTA 服务器，验证要点见 §7。

### B. 解容器 + 求链接基址

LK 是「容器头 + payload」。找自拷贝常量或入口处的搬运地址，得到 `BASE`，
然后 `VA = BASE + (file_off − payload_start)`。用若干字符串指针做自洽校验。

### C. 重建命令注册表

不要用字符串绝对地址交叉引用（新版 LK 普遍 PC 相对取址）。做法：

1. 找 dispatcher（形如：取命令串 → 按空格分隔 → 遍历表 → 比对 prefix）
2. 找注册表初始化序列：连续 `ldr r0,<prefix字符串>; movs r2,<flag>; mov r3,<flag>; bl <register>`
3. 逐项解出 `(prefix, handler, flag2, flag3)`，并算出 dispatcher 的放行条件

产出：**锁定态可达命令清单**。

### D. 找溢出点 + 算偏移

在可达命令的 handler 里搜无边界拷贝：

- 典型形态：`push {..,lr}; sub sp,#N` 后紧跟 `strcpy(dst, src)` / `memcpy(dst, src, len)`（len 来自输入）
- 算 `dst − sp`，再看 `push` 保存了哪些寄存器、LR 落在栈上哪个偏移
- **偏移 = saved_LR 地址 − dst**

同时确认 `src` 的来源：命令串的第几个字节开始（取决于分隔符/key 规则），
把「前缀 + 分隔符 + key」的总长度算进去，反推 payload 起始真实位移。

### E. 找 gadget

在镜像里搜把锁状态写成 unlocked 的最短代码路径，形态通常有三类：

| 形态 | 例 | 优劣 |
|---|---|---|
| `movs r0,#<unlocked>; bl <set_lock_state>` | 直调 | 最优：4 字节，无副作用 |
| 某函数尾部进入，寄存器已就绪 | 间断进入 | 可用，但要注意后续的 canary/落盘 |
| 完整 ROP 链 | 多 gadget | 需要可控栈，很少划算 |

**必须核对返回值语义**，别把「锁定」当成「解锁」：

- `set_lock_state` 的入参值 → 语义映射（反汇编那个读 `[seccfg+off]` 并分档的判定函数，
  看哪些值落在「锁定」哪一档）
- 函数返回 `0` 是成功还是失败（很多 MTK 风格是「非 0 = 出错」，别想当然）

### F. 发包 + 验收

见 §5、§6。

---

## 4. 定位技巧（C 步和 D 步的实际做法）

1. **dispatcher 的放行条件分两种风格**：`flag2`/`flag3` 单独判定，或 `flag + is_unlocked()` 组合。
   后者要额外找 `is_unlocked` 的实现，并确认你的命令恰好落在「两个分支都放行」的集合里。
2. **字符串引用用「PC 相对池」重解**：`ldr rX,[pc,#imm]` 取到常量 → 下一条 `add rX,pc` 得到真实地址。
   写个引擎扫全镜像，把「字符串 ↔ 引用点」建表，比肉眼找快一个量级。
3. **handler 字节签名**比地址可靠：`push + sub sp` 的具体编码组合 + 紧随的 `bl strcpy` 就是一个指纹。
4. **`capstone` 遇到 `.byte` 就停**是因为指令边界错位。碰到可疑点用「手动线性扫、遇错跳 2 字节」
   的兜底循环重新反汇编，别相信断点处的输出（PD2230 上就因此一度算错 `src` 偏移 3 字节）。

---

## 5. 传输层：CLI 还是裸 USB

这是最容易翻车、而原文没有覆盖的一环。

**先确定 LK 的收包语义**，看调用方而不是看 `usb_read` 本身：

```
memset(buf, 0, BIG);
len = usb_read(buf, LIMIT);
buf[len] = 0;
```

- `LIMIT` 如果就是命令串上限 → **裸 ASCII，无长度前缀** → 必须自己发原始字节
- 若 LK 自己解析 4/8 字节长度头 → `fastboot.exe` 可以直接用

**`fastboot.exe` 的封装**：`8 字节 ASCII 十六进制长度 + 命令`。这 8 字节也吃 64 字节额度，
所以在「裸包 64 字节」的机型上，payload 会被截断。**判据很简单**：用 pyusb 发一条纯 ASCII 命令，
看它是否正常回包 —— 回了就是裸包语义。

```python
# 枚举 → 端点号以本机为准
dev = usb.core.find(idVendor=..., idProduct=...)
dev.set_configuration(); usb.util.claim_interface(dev, 0)
dev.write(EP_OUT, payload)          # 裸字节，无长度头
resp = dev.read(EP_IN, 512, timeout)
```

MTK 常见 fastboot PID：`0x201c`（正常）、`0x0003`/`0x2000`（preloader/BROM，别碰）。

---

## 6. 验收：读 LK 自己的判断，别读 shell 属性

| 层 | 手段 | 可信度 |
|---|---|---|
| 系统属性 | `ro.boot.verifiedbootstate=orange`、`ro.boot.flash.locked=0`、`ro.boot.vbmeta.device_state=unlocked` | 旁证 |
| **LK 自报** | `fastboot getvar unlocked` / `getvar secure` | **权威**（走的是 LK 里那个分档判定函数） |
| 写权限 | `fastboot flash <不存在的分区>` → 期望「分区不存在」而不是「not allowed in locked state」 | 零写入探针 |

**预期副作用清单**（不是故障）：

- 解锁改变 verified boot 状态 → `/data` 的 FBE 密钥失效 → 厂商强制恢复出厂
- 此阶段 `adb`/`fastboot` 可能**完全不可见**（recovery 的 `adbd` 常为 `disabled`、`sys.usb.config=none`）
- 数据清空后 `adb` 会变 `unauthorized`，需要在屏幕点一次授权

**回滚素材**：整包里的 `.img` 就是等价备份。解锁后 `fastboot flash` 已可用，
所以「恢复出厂顺手删掉设备上的 OTA 包」不构成风险 —— 前提是 PC 上留着那份包。

---

## 7. 官方整包的取用与校验（对齐基线用）

1. **取包**：厂商 OTA 服务器直链，形如 `https://<ota-host>/upgrade/oem/files/<file>.zip`，
   机型标识 + 版本号粒度即可查到（第三方查询器可代劳）。
2. **开刷前逐项校验**（缺一项就别刷）：

   | 项 | 要求 |
   |---|---|
   | `META-INF/com/android/metadata` → `pre-device` | == 你的 board 名 |
   | `anti-rollback-level` | `0`（否则刷完不能降级） |
   | `ota-required-cache` | 不超过 `/cache` 可用空间 |
   | `updater-script` 白名单 | 含你的 `ro.<vendor>.oem.name` / hardware version |
   | `updater-script` 里 `wipe` / `format(` / `erase` | **必须没有** |
   | 包内 entry CRC | 全部通过（大包尤其要查） |

3. **送进设备**：`adb push <zip> /sdcard/`（保持原文件名）
4. **装**：`adb reboot recovery` → 安装系统软件 → **手机存储**（不是外置 SD）
5. **验收**：`ro.build.version.incremental` == 包内 `post-build-incremental`；
   `getvar version-bootloader` 尾部 == 包内 `lk.img` 构建戳

---

## 8. 与原文的三处必要修正

1. **传输层**：原文 payload 能塞进 `fastboot` CLI；裸包语义的机型**不能**，8 字节长度头会吃掉额度。
2. **基线获取方向**：原文「从设备 dump lk 再分析」在无 root、recovery 无 adb 的机型上不成立，
   只能「用官方包把设备刷成同版本」。
3. **定位技术**：新 LK 用 PC 相对取址，字符串绝对地址 xref 彻底失效 → 必须重建注册表；
   且 secured 判定常是 `flag + is_unlocked()` 组合而非单 flag。

---

## 9. 失败模式对照表

| 现象 | 大概率原因 | 处理 |
|---|---|---|
| 命令回 `unknown command` / `not allowed in locked state` | C1 不成立，选错入口 | 回 C 步换命令 |
| 发完包毫无反应，设备照常 | payload 没到溢出点（前缀/分隔符/偏移算错） | 做「无损对照」验证偏移（见 §10） |
| 发完包立刻复位，但状态没变 | gadget 地址错 / 没命中 `movs r0,#unlocked` | 核对 gadget VA 的 Thumb 位（`VA+1`） |
| 状态变了但 `getvar` 仍报锁定 | 写盘失败（未落盘）或写了「锁定档」的值 | 核对返回值语义 + 落盘函数是否真的被调到 |
| `unlocked=yes` 但 `secure=yes` | 还有 efuse/熔断级校验 | 此路终止 |
| 发包后 USB 长时间不回来 | 设备进了 recovery 做恢复出厂 | 等它重启；别在这阶段找设备 |

---

## 10. 偏移校准：用「无损对照」而不是「故意崩溃」

低价但高信息量的做法：**构造一个刚好不碰到 saved LR 的 payload**，证明拷贝确实落在那个栈缓冲上。

```
payload = 前缀 + 分隔符 + "A" * N,  其中 N = (到 saved r4 的偏移) − 1
```

多写的那一个 NUL 正好落在 saved r4 前一个字节，r4/r5/LR 全完好。

- 通过判据：LK 正常回包、不断连、不重启
- 失败判据：任何异常 → 偏移算错，回 D 步

**为什么不直接写坏 LR 看崩不崩**：崩溃在「偏移对但没写进该缓冲」和「偏移错」两种情况下
表现相同，且会白掉一次复位，信息量反而低。

---

## 11. 新机型上手检查清单

```
[ ] 拿到与设备同源的 lk.img（官方整包 + 构建戳对齐 + md5 比对）
[ ] 求出 BASE，VA 映射自洽
[ ] 重建命令注册表 → 列出锁定态可达命令
[ ] 在可达命令里找无边界拷贝 → 算出到 saved LR 的偏移 O
[ ] 算出 payload 预算：P = 单包 − 前缀 − 2，要求 P ≥ O + 4
[ ] 找 gadget：movs r0,#<unlocked>; bl <set_lock_state> → 4 字节地址
[ ] 核对 lock_state 值域：哪些值算锁定（反汇编判定函数，别猜）
[ ] 确定收包语义：裸包 or 带长度头 → 决定 pyusb / CLI
[ ] 做无损对照，偏移确认
[ ] 开火
[ ] 验收：getvar unlocked / secure + 零写入 flash 探针
[ ] 记录：整包留在 PC，恢复路径写进文档
```

任何一项过不了就停 —— 这套方法的成本几乎全在「假设错了还继续往下做」。
