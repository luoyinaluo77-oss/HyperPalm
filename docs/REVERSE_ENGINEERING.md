# 小米平板 8（yupei）触控栈逆向与底层排查笔记

> 适用范围：小米平板 8（`yupei` / `25097RP43C`，HyperOS 4 / Android 17），触控 IC 为 Novatek NT36532 TDDI，内核驱动为 `nt36532_touch.ko`。
>
> **阅读前说明**：HyperPalm 现行防误触方案为**纯用户态实现**（运行时 `bind mount` 旁路原厂 HAL 的 `palm_process` + 用户态守护进程 `palmd` 过滤），**不需要也不依赖**刷写驱动、修改固件或关闭 `dm-verity`。本文汇总项目研发过程中验证的触控栈逆向结论、HAL 地址偏移、热图/诊断驱动改法、固件双 CRC 算法及分区刷写避坑记录，供有需者参考。

---

## 一、触控栈链路与核心结论

```text
NT36532 触控 IC（电容扫描、原始帧、原始触点包）
        │  SPI / 共享内存
        ▼
内核驱动 nt36532_touch.ko（收包、搬运与事件通知，不做掌拒判定）
        │
        ▼
用户态 HAL：vendor.xiaomi.hw.touchfeature-service
   ├─ libtouchreport_alg.so：原始帧 → 连通域 / 椭圆拟合 / 形状分类 / MLP → palm_process
   └─ libtouchreport_hal.so：report_point_all → hal_finger_event_report（输出 evdev 事件）
        │
        ▼
/dev/input/event10（NVTCapacitiveTouchScreen，MT-B）
        │
        ▼
Android InputReader → 系统 / 应用
```

### 1.1 层级与责任边界

- **掌拒入口在用户态 HAL**：手掌抑制判定位于 `libtouchreport_alg.so` 的 `palm_process`，不在触控 IC 固件、内核驱动或 Android Framework 中。
- **单点旁路即可恢复全量上报**：将 `palm_process` 入口替换为 `mov w0, #0; ret`（AArch64 `00 00 80 52 c0 03 5f d6`），即可使手掌、手指与第三方电容笔触点同时经 `/dev/input/event10` 上报；不能绕过整库，否则整个触控坐标计算失效。
- **压掌时 IC 仍在全速扫描**：手掌大面积覆盖屏幕时触控中断率仍维持约 120 Hz，说明无事件输出是 HAL 主动抑制，而非 IC 停扫。原厂主动协议笔走独立的 `CapacitivePen` 节点（`event11/12/13`），通用电容笔与被动笔只能落在 `event10`。
- **原厂驱动仅负责搬运数据**：`nt36532_touch.ko` 未 strip，共 241 个函数符号；匹配 `palm|pen` 的 16 个符号全部与 `pen` 相关，无 `palm` 控制参数；`nvt_ts_work_func`（3068 B）只完成收包与上报。驱动不支持安全热卸载（`rmmod` 会导致内核崩溃）。
- **HAL 内部存在未上报的富特征**：`libtouchreport_alg.so` 在普通电容触控主流程中已计算椭圆长短轴/方向角/`shape_ratio`、连通域形状分类码、原始帧统计以及原厂 MLP 输出，但这些字段在两处被丢弃：
  1. `alg_report_point_process` 压缩为 `0x40 B` 描述符数组时仅保留基础坐标与 `touch_major`；
  2. `libtouchreport_hal.so:hal_finger_event_report` 仅向 `event10` 写出 6 类常规 MT-B 字段。

### 1.2 `/dev/input/event10` 数据特征

- **输入能力与量纲**：MT-B 直接触控屏（`INPUT_PROP_DIRECT`），`SLOT 0~9`、`TRACKING_ID 0~65535`、`POSITION_X 0~213599`、`POSITION_Y 0~319999`、`TOUCH_MAJOR 0~255`、`PRESSURE 0~1`（二值），无 `ABS_MT_TOOL_TYPE` 与 `BTN_TOOL_PEN`。量纲为 **100 raw ≈ 1 px**。
- **面积分布重叠**：关闭 HAL 掌拒后，笔尖 `maj` 约 1~7、手指约 7~14（偶达 16）、手掌主点首帧 8~26 后涨至 50~141+、手掌卫星点 17~44、掌缘小点可低至 8~9。单靠面积阈值无法可靠区分，必须联合面积、掌区空间距离与时间轨迹身份。
- **分裂与 ID 瞬移交接**：手掌常分裂为 4 个以上 slot 与短命卫星点并频繁更换 tracking ID；HAL 还会复用同一 tracking ID 在掌位与笔位间瞬移交接（实测单帧跳变可达 26k~61k raw），用户态过滤不能假设同一 ID 归属恒定。
- **坐标量程与旋转无关**：`event10` 原始量程固定，横竖屏仅由系统侧旋转映射，过滤阈值可直接按 raw 坐标对称定义。

### 1.3 起笔锁距死区（`get_lock_dis`）

- 通用电容笔（`event10` 无工具类型）走手指防抖路径，调用 `libtouchreport_alg.so` 的 `get_lock_dis`（`0x33e88`），返回值与 `point_dis`（`0x2f0f4`）的 raw 欧氏距离比较（`100 raw = 1 px`）。官方主动协议笔则走独立符号 `get_stylus_lock_dis`。
- 原厂对小笔尖（`maj = 3~4`）慢速起笔存在约 20 px 锁距死区，超过阈值解锁时会产生约 18 px 单帧突跃。
- `get_lock_dis` 唯一 `ret` 在 `0x34dfc`，各分支返回路径汇聚至 `0x34ddc`（`mov w0, w24`）。单点替换为 `mov w0, #300`（`80 25 80 52`，即 3.0 px ≈ 0.23 mm）可将解锁突跃压至 `<= 3 px`。由于该函数不区分手指与电容笔，修改会全局降低手指防抖死区，因此 HyperPalm 仅将其作为默认关闭的可选增强项。

### 1.4 充电状态链路与浮地断触（LGM）根因

充电状态在触控栈中存在两条独立下发路径：

1. **驱动 → IC（SPI）**：`nvt_power_supply_work` 读取 `power_supply_is_system_supplied()`，调用 `nvt_set_charge_state` 写 `ts+0x150` 并通过 SPI 发送 `50 00 51`（未充电）或 `50 00 53`（充电）。无用户态 proc/sysfs 直接触发入口；`/proc/xm_htc_charger` 走的是 `nvt_set_extend_custom_cmd(0x10, val)`，并非该命令。
2. **`xiaomi_touch` → HAL/ALG（THP `0x3f2`）**：`xiaomi_power_supply_work` 读取 `POWER_SUPPLY_PROP_ONLINE`，以 THP common data `cmd 0x3f2`（值 5/3/0）发往用户态。`libtouchreport_alg.so` 在 `alg_receive_common_data`（`case 0x3f2`）写入 `tp_param+0x131`，影响降噪、IIR、基线差、锁距与大指判定；`libtouchreport_hal.so` 同步置位 `base+0x51b90` halfword 的 bit2 供 vsync 状态机读取。

**实测对照结论**：拔电且佩戴全包绝缘壳时手掌压屏导致电容笔无信号/断触，根因为物理 **LGM（Low Grounding Mass，低接地质量/浮地）共模拉偏**，而非充电状态参数切换：
- 在 ALG 中强行将 `0x3f2` 写死为充电态（`5`），断触现象无改善；
- 连接不接市电的浮空充电宝（系统显示充电，且同时触发驱动 SPI `50 00 53` 与 THP `0x3f2`），依然断触至无信号；
- 通过原始 40×60 电容热图观测，拔电戴绝缘壳压掌时整屏信号退化至底噪（`>5σ` 格数为 0）；而在同样纯电池状态下，仅用另一只手接触金属边框，手掌与被动笔信号即刻恢复（笔尖 SNR 41~62）。

该问题发生在触控 IC 采样阶段之前，软件无法绕过，需通过人体或大地与机身金属中框形成参考地耦合解决。

### 1.5 运行时与平台约束

- **无效路径与危险节点**：`ITouchFeature` AIDL mode `0~8`、THP 扩展命令（3000~3060 段无 PALM 项）以及 Android Framework/LSPosed 均无法关闭 HAL 掌拒。以下调试节点严禁随意读写：
  - `/proc/nvt_diff`：读取单帧即可导致触控死锁；
  - `/proc/nvt_raw`：会关闭 ESD 并切换测试模式；
  - 部分 `/proc/xm_htc_*` 写节点可能破坏触控状态。
- **`/odm` 只读与挂载约束**：`/odm` 为只读 `erofs`，运行时替换只能使用 `bind mount`，且补丁副本必须带 `u:object_r:vendor_file:s0` SELinux 标签；卸载需循环执行 `umount -l` 直至 `mountinfo` 清零且文件 `md5` 恢复原厂，防止多层叠挂。
- **Mount Namespace 隔离**：KernelSU 授予 App 的 `su` 位于隔离 mount namespace，涉及全局 `bind mount` 或重启 `touchfeature-service` 的脚本必须通过 `nsenter -t 1 -m` 进入 init 全局命名空间。
- **虚拟输入设备要求**：通过 `/dev/uinput` 重建触控屏时，须完整复刻 `event10` 坐标量程、`INPUT_PROP_DIRECT` 与 MT-B 能力，并原样透传 `KEY_WAKEUP` / `KEY_POWER` 以保留息屏双击亮屏。

---

## 二、HAL 函数地址与结构体偏移附录

> **适用原厂版本**：
> - `libtouchreport_alg.so`：`md5 = 8a1432861ba3f0a555b63357ecc95553`
> - `libtouchreport_hal.so`：`md5 = c50ff88e1af325ec876dc62d77d99077`
> - `xiaomi_touch.ko`：`md5 = 2fe8467a56e0ce85a11b4d64848fcd0e`
> - `nt36532_touch.ko`：`md5 = 70ea31a840a72af4e7de295e1c63f36f`
>
> 地址均为相对各自二进制加载基址的偏移；系统 OTA 后须重新校验。

### 2.1 HAL 补丁点

| 用途 | 目标库与偏移 | 原字节 | 补丁字节 | 说明 |
|---|---:|---|---|---|
| 关闭原厂掌拒（必选） | `alg` `0x4e708` | `ff 83 06 d1 ee 83 00 fd` | `00 00 80 52 c0 03 5f d6` | `palm_process` 入口改为 `mov w0, #0; ret`；补丁后 `md5 = c8bb87dadf90367c83f0d883562d736e` |
| 低锁距增强（可选叠加） | `alg` `0x34ddc` | `e0 03 18 2a` | `80 25 80 52` | `get_lock_dis` 返回汇聚点 `mov w0, w24` → `mov w0, #300`；叠加后 `md5 = 77873f61b44fdf23636033123402b933` |
| 强制充电态 `0x3f2=5`（仅实验） | `alg` `0x17f90` | — | `b5 00 80 52 0d 00 00 14` | `movz w21, #5; b 0x17fc8`；已证实对浮地断触无效，不建议启用 |

### 2.2 关键函数偏移

| 模块 | 函数名 | 偏移 | 作用 |
|---|---|---:|---|
| `alg` | `alg_compute_points_core` | `0x2f94c` | 主管线：`palm_process(ctx,0)` → `search_connected_domain` → `palm_process(ctx,1)` → `check_domain_shape` → `caculate_coordinates` → `process_finger` → `curve_smooth` → `alg_input_report` |
| `alg` | `search_connected_domain` | `0x2c250` | 计算并写入 `Domain[]` 的 `shape_ratio`、半径、线宽、方向角 |
| `alg` | `fitting_ellipse` | `0x2d544` | 基于二阶中心矩拟合椭圆，唯一调用者为 `caculate_angle`（`0x2db48` → `0x2dc48`） |
| `alg` | `caculate_coordinates` | `0x2dfb8` | 坐标计算，内部调用 `caculate_angle` |
| `alg` | `predict_model` | `0x30d14` | 接收 18 个 float 输入，向 `ai_filter_data` 写入 3 组 MLP 原始输出向量 |
| `alg` | `get_lock_dis` | `0x33e88` | 锁距计算（长度 `0x109c`），由 `jitter_filter_down`(`0x358e4`) / `jitter_filter_move`(`0x35cd8`) / `jitter_filter`(`0x363f0`) 经 PLT `0x910f0` 调用 |
| `alg` | `palm_process` | `0x4e708` | 掌拒判定主入口（每帧以 `w1=0`/`w1=1` 调用两次）；`0x4ff68` 为去抖计数辅助函数 |
| `alg` | `check_domain_shape` | `0x64878` | 写入 `Domain[]` 形状分类码（`+0x130`）与离散度（`+0x2f8`） |
| `alg` | `alg_report_point_process` | `0x1ae04` | 第一处特征丢弃：压缩为 `0x40 B` 上报描述符数组（BSS `0x9c9b0`） |
| `alg` | `alg_receive_common_data` | `0x17a14` | THP common data 入口；`case 0x3f2` 在 `0x17f90`，存储至 `tp_param+0x131`（`0x17fc8`） |
| `hal` | `report_point_all` | `0x2162c` | 遍历 `0x40 B` 描述符并分发（v2 入口 `add_report_point_to_timer_buf` 在 `0x26380`） |
| `hal` | `hal_finger_event_report` | `0x24e98` | 第二处特征丢弃：仅向 `event10`（fd 位于 `[0x51ca8]`）发出基础 evdev 事件 |
| `hal` | `0x3f2` 充电态处理 | `~0x229d4` | 置位 `base+0x51b90` halfword bit2，供 vsync 状态机（`0x23e88`）读取 |
| `xt` | `xiaomi_power_supply_work` | `0x08008ab8` | 读取 `POWER_SUPPLY_PROP_ONLINE` 并发送 THP `cmd 0x3f2` |
| `nt` | `nvt_set_charge_state` | `0x0804358c` | 写 `ts+0x150`，经 SPI 下发 `50 00 51`/`50 00 53`（由 `nvt_power_supply_work` `0x08042e50` 调用） |
| `nt` | `nvt_xm_htc_set_charger` | `0x08050770` | `/proc/xm_htc_charger`（`0x0805d510`）后端，调用 `nvt_set_extend_custom_cmd(0x10, val)` |

`libtouchreport_alg.so` 中读取充电状态（`tp_param+0x131`）的部分位置包括：`focal_update_noise_value_process`(`0x26ad8`)、`focal_nf_drop_frame_data_process`(`0x26cc4`)、`tddi_nf_neg_diff_bending`(`0x272cc`)、`get_base_delta`(`0x27654`)、`big_thumb_down_judge`(`0x33034`)、`get_lock_dis`(`0x33e88`)、`get_iir_param`(`0x36470`)、`get_kalman_para`(`0x36ab4`)。

### 2.3 `libtouchreport_alg.so` 关键内存布局

- **`ctx` 全局指针**：`base + 0x9c9a0`
- **块几何记录（`fitting_ellipse` 输出）**：`ctx + 0x3de18 + idx * 0x138`
  - `+0x00..+0x0c`：bbox（`int32 × 4`）
  - `+0x84`：椭圆方向角（`int32`，`0..180°`）
  - `+0x8c` / `+0x90`：长短轴（`int32 × 2`）
  - `+0x94`：`shape_ratio = axis0 / axis1`（`float`）
  - `+0x130`：块级 palm 标志（`int32`）
- **`Domain[]`**：`ctx + 0x31e18`，stride `0x300`（`DomainB[]` 在 `ctx + 0x37e18`）
  - `+0xe0`：`palm_count`（`int32`）
  - `+0xe4`：`shape_ratio`（`float`）
  - `+0xe8`：最大半径 / 伸距（`float`）
  - `+0xec`：`2×` 垂直线宽（`float`）
  - `+0xf0`：方向角（`float`，度）
  - `+0x130`：域形状分类码（`int32`）
  - `+0x2f8`：离散度（`float`）
- **配置/状态区 `ctx->[0x40]`**：`+0x120` palm status byte、`+0x3fb/+0x40b` 椭圆尺度因子、`+0x61d` `stylus_active`、`+0x6e1` `model result`、`+0x6d4` 防抖计数。
- **接触槽记录 `ctx + i * 0xb4`**：`+0x00` 有效标志、`+0x08` 状态、`+0x14/+0x18` X/Y、`+0x34` `touch_major`、`+0x51` flag、`+0xac` palm 标志（非 0 时上报 `major` 置 256）、`+0xb0` tracking ID。
- **`ai_filter_data`**：`base + 0xb0b98`（12 槽 × `0x108`），`+0xd8` / `+0xe8` / `+0xf8` 存放 `predict_model` 写出的 3 组 MLP 原始输出向量（每组 16 B）。
- **`0x40 B` 上报描述符（BSS `0x9c9b0`）**：`+0x00` type、`+0x04` flag、`+0x08/+0x0c` x/y、`+0x10` id、`+0x14` slot、`+0x18` `touch_major`、`+0x1c..+0x38` 未使用、`+0x3c` action。

### 2.4 `ITouchFeature` AIDL 协议参考

服务名：`vendor.xiaomi.hw.touchfeature.ITouchFeature/default`。

- Transaction codes：`1` `getModeCurValue`、`2` `getModeDefaultValue`、`3` `getModeMaxValue`、`4` `getModeMinValue`、`5` `getModeValue`、`6` `getTouchEvent`、`7` `modeReset`、`8` `setModeLongValue`、`9` `setModeValue`、`10` `getModeCurValueString`、`11` `getModeWhiteList`、`12/13` `register/unregisterCallback`、`14` `setModePackageName`。
- `touchId = 0` 下可用 mode（`10+` 不存在；`touchId = 1` 未注册）：
  - `0` `Touch_Nonui_Mode`、`1` `Touch_Debug_Level`、`2` `Touch_Power_Status`、`3` `Touch_Stylus_Enable`、`4` `Touch_Performance_Mode`、`5` `Touch_Stylus_Hopping_Mode`、`6` `Touch_Passive_Pen_Mode`（可写但对防误触无效）、`7` `Touch_Stylus_Quick_Note_Mode`、`8` `Touch_Is_In_Input_Method`、`9` `Touch_Palm_Sensor`（不可写，驱动返回不支持）。

---

## 三、热图与诊断驱动改法（`nt36532_touch.ko`）

> 如需在脱离 HAL 干扰的情况下观测 NT36532 原始电容热图或固件内部日志，只能通过修改驱动 `/vendor_dlkm/lib/modules/nt36532_touch.ko` 的只读 proc 节点实现。**日常使用 HyperPalm 无需执行本节操作。**

### 3.1 改造入口：`/proc/nvt_eventbuf_debug`

原厂驱动（`md5 = 70ea31a840a72af4e7de295e1c63f36f`）中的 `nvt_eventbuf_debug_read` 默认仅从 `evbuf`（`[x8, #0x1848]`）拷贝 256 B 且返回 `0`，对用户态不可直接读出完整原始帧。通过原地修补该函数中 4 条 AArch64 指令（`.text + 0x1e300..0x1e334`，对应 `.ko` 文件偏移 `0x57304..0x5733b`），可派生出以下诊断变体：

#### 变体 A：原始热图帧导出（5192 B）

仅改动 12 字节（4 条指令），将数据源切到 `data_buf + 0x101`（跳过前 257 B 命令与触点包），直接向用户态返回 `5192 B` 原始电容帧，不影响正常触控上报：

| `.text` 偏移 | `.ko` 文件偏移 | 原指令 | 补丁指令 | 作用 |
|---:|---:|---|---|---|
| `0x1e300` | `0x57304` | `mov w2, #0x100` | `movz w2, #0x1448` (`0x52828902`) | 拷贝长度 `256` → `5192` |
| `0x1e314` | `0x57318` | `ldr x8, [x8, #0x1848]` | `ldr x8, [x8, #0x3d8]` | 源指针 `evbuf` → `data_buf` |
| `0x1e318` | `0x5731c` | `mov x1, x8` | `add x1, x8, #0x101` (`0x91040501`) | 跳过前 257 B |
| `0x1e334` | `0x57338` | `b.ne ...` | `movz w0, #0x1448` (`0x52828900`) | 返回值改为 `5192` |

#### 变体 B：全量 `data_buf` 导出（5449 B）

在变体 A 基础上再改 3 处，从 `data_buf + 0` 导出全部 `5449 B`（命令 + 256 B 触点区 + 5192 B 热图帧），便于将触点包与电容矩阵对齐分析：

- `0x57304`：`movz w2, #0x1549`（拷贝长度 `5449`）
- `0x5731c`：`mov x1, x8`（不跳过前 257 B）
- `0x57338`：`movz w0, #0x1549`（返回值 `5449`）

#### 变体 C：固件历史与流程日志触发

通过调整 `nvt_eventbuf_debug_read` 分支，使读取 `/proc/nvt_eventbuf_debug` 时在内核日志（`dmesg`）中触发 `nvt_read_fw_history`（每段 64 B）与 `nvt_read_print_fw_flow_debug_message`（每段 176 B）打印，用于排查固件状态机流转。

### 3.2 原始热图帧结构与采集要点

- **帧结构（5192 B）**：
  - `+0..+63`（64 B）：帧头；
  - `+64..+4863`（4800 B）：`2400` 个小端有符号 `int16`，排列为 **40 行 × 60 列**，空间分辨率约 `6.8 mm / 格`；
  - `+4864..+5191`（328 B）：尾部常量。
- **采集方式**：该 proc 节点忽略 `f_pos`，**每采集一帧必须重新 `open()`**（例如每次单次执行 `dd if=/proc/nvt_eventbuf_debug bs=5192 count=1`；变体 B 则需 `bs=5449`）。
- **坐标折返坑**：热图轴向与屏幕坐标并非全屏单调线性——`r → x` 近似线性（约 55 px/格），而 `c → y` 在 `c = 15/16` 附近存在硬件分段折返（实测 `c = 13.5 → y = 3088`、`c = 16.0 → y = 81`，相邻列跳变约 3000 px）。因此若未来使用热图辅助判定，适合做区域掩码裁判，不宜直接替代原厂坐标解算。

---

## 四、触控固件格式与双头双 CRC 校验

> 目标文件：`/odm/firmware/novatek_nt36532_yupei_fw_{boe,csot}.bin`（NDS32 架构，未加密）。固件内未发现掌拒开关，且驱动关闭 `hw_crc` 会导致触控完全失效；本节记录完整校验结构，避免重复踩坑。

### 4.1 固件头与启动向量

固件头部占 `0x200` 字节，由**两份完全对等的 `0x100` 字节副本**组成（`0x000..0x0FF` 与 `0x100..0x1FF`）：

| 偏移（副本1 / 副本2） | 长度 | 含义 |
|---|---:|---|
| `0x00` / `0x100` | 4 B | ILM 文件偏移（`0x200`，加载至 SRAM `0x00000000`） |
| `0x08` / `0x108` | 4 B | ILM 长度（`0x1A05F` = 106,591 B） |
| `0x0C` / `0x10C` | 4 B | DLM 文件偏移（`0x22000`，加载至 SRAM `0x00100000`） |
| `0x14` / `0x114` | 4 B | DLM 长度（`0x140A7` = 82,087 B） |
| `0x18` / `0x118` | 4 B | ILM golden 硬件 CRC |
| `0x1C` / `0x11C` | 4 B | DLM golden 硬件 CRC |
| `0x30` / `0x130` 起 | `0x10 B/项` | info 段表 |
| `0xFC` / `0x1FC` | 4 B | 配置块 CRC |

NDS32 启动向量（相对 ILM 起点）：`0x000: j 0x344`（reset）→ `0x344` 初始化（`gp = 0x116CF8`、配置 `IVB` 与栈）→ `0x4AE`（异常/中断入口）。

### 4.2 双层 CRC 校验规则与常见误区

触控 IC 加载固件时会同时校验**头部配置块 CRC** 与 **ILM/DLM 硬件 CRC**，两处任一不匹配都会拒载：

1. **配置块 CRC（`0xFC` 与 `0x1FC`）**：
   - 常规字节序的 IEEE / MPEG2 / BZIP2 CRC-32 均无法命中。
   - 实测确认为：分别取 `0x000..0x0FB` 与 `0x100..0x1FB`（各 252 B），**每 4 字节做字节序反转（`bswap4`）** 后，计算 MSB-first 非反射 CRC-32（`poly = 0x04C11DB7`、`init = 0xFFFFFFFF`、`xorout = 0`），小端写回 `0xFC` 与 `0x1FC`。
   - 修改 `0x18/0x1C` 的 golden CRC 时，**必须同步更新第二份副本 `0x118/0x11C` 并重算两份配置块 CRC**。
2. **ILM / DLM 硬件 CRC（`0x18/0x1C` 与 `0x118/0x11C`）**：
   - 实测 ILM 硬件 CRC 算法为非反射 CRC-32：`poly = 0x04C11DB7`、`init = 0x63C8584A`、`xorout = 0xF878A62C`，校验范围自文件偏移 `0x204` 起共 `0x1A05F` 字节（注意起点比 ILM 文件偏移 `0x200` 晚 4 字节）。
   - **利用 GF(2) 线性性反推/补偿**：即使在未知硬件 CRC 初值或范围时，也可把硬件校验结果视作仿射变换 `R(x) = B ⊕ L(x)`：
     - 翻转目标位置 `X` 与闲置补偿位置 `Y` 的各个 bit，在设备上读取 `dmesg` 打印的硬件 CRC 差分，即可用 GF(2) 高斯消元求出 4 字节补偿值写入 `Y`，使修改指令后的固件保持原厂 golden CRC 不变；
     - 同理，对 golden 字段本身做 33 次标定（`g = 0` 及 32 个单位向量）可解不动点 `(I ⊕ L)(g) = B`，直接求得满足 `R(g) = g` 的合法 golden 值。

---

## 五、分区刷写与系统校验避坑（`vendor_dlkm` / `erofs` / AVB）

本节仅适用于确需修改并刷写 `vendor_dlkm` 驱动分区的调试场景。操作前务必先完整备份原厂 `vendor_dlkm` 与 `vbmeta_a`。

### 5.1 逻辑分区与 `fastbootd`

- `/vendor_dlkm` 是 `super` 内的只读 `erofs` 逻辑分区（`/vendor/lib/modules/nt36532_touch.ko` 为指向它的软链），不能直接复制替换 `.ko`。
- 刷写 `vendor_dlkm` 必须进入 **fastbootd**（`adb reboot fastboot`，或在 bootloader 下执行 `fastboot reboot fastboot`）；在传统 bootloader 下无法直接刷入逻辑分区。
- 刷入等长镜像时，fastbootd 仍会打印 `Resizing 'vendor_dlkm_a' OKAY`，属正常流程，切勿中断。

### 5.2 AVB 与 `dm-verity` 的三个致命坑

1. **只关 `verity`，禁止加 `--disable-verification`**：
   关闭 `dm-verity` 时应执行 `fastboot --disable-verity flash vbmeta_a <stock_vbmeta.img>`；实测同时附加 `--disable-verification` 会导致设备卡在开机 Logo 无法进入系统。
2. **刷完 `vbmeta` 必须补设活动槽位**：
   执行完上述 `vbmeta_a` 刷写后，需补跑 `fastboot --set-active=a`（或当前对应槽位），否则可能无法正常引导。
3. **哈希树截断后不能刷回原厂 `vbmeta`**：
   原厂 `vendor_dlkm` 镜像尾部带有 AVB `dm-verity` 哈希树；自行用 `mkfs.erofs` 重打包并按无哈希树大小对齐后，原哈希树已被截断，此时若重新刷回开启 verity 的原厂 `vbmeta_a` 会导致无限重启。恢复原厂 verity 必须先刷回带完整哈希树的原厂整分区镜像。

### 5.3 `erofs` 重打包与 SELinux `xattr`

1. **解包必须保留扩展属性**：使用 `fsck.erofs --extract=<dir> --overwrite --xattrs <image>`。遗漏 `--xattrs` 会丢失 SELinux 标签，导致刷入后黑屏无法启动。若已丢失，须对整棵解压目录递归执行 `chcon -R u:object_r:vendor_file:s0 <dir>`（不能只改单个 `.ko`）。
2. **保持文件系统参数与原镜像一致**：重打包 `mkfs.erofs` 需保留 block 大小 `4096`、压缩参数 `-zlz4hc,12 --all-root --ignore-mtime` 以及原分区的 UUID 与时间戳。
3. **严控镜像大小，避免超分区扩容事故**：
   重打包镜像应**补零对齐至当前分区大小**，不要随意刷入大于当前分区的自定义镜像。若 `super` 剩余空间不足，强行触发 `vendor_dlkm` 扩容可能导致黑屏与 ADB 失联。
4. **刷前先本机 loop 挂载自检**：在设备上临时 `setenforce 0` → `losetup` + `mount -t erofs -o ro` → 检查 `ls -laZ` 是否为 `u:object_r:vendor_file:s0` 且驱动 `md5` 符合预期 → 卸载并成对恢复 `setenforce 1`，确认无误后再进 `fastbootd` 刷写。

### 5.4 内核模块校验与黑屏抢救

- **版本与签名约束**：内核驱动受 `vermagic`（`6.6.57-4k-g34b7c5063ce7`）与模块签名校验限制，不能跨机型或跨 OTA 版本混用驱动镜像；原地二进制修补少量指令比从源码重编更易保持兼容，但系统更新后仍需重新提取基线 `.ko`。
- **驱动身份核对**：热图版（`ffda4018…`）不影响正常触控，但并非原厂；校验是否已恢复真正原厂驱动应核对 `md5 = 70ea31a840a72af4e7de295e1c63f36f`。
- **黑屏/失联抢救路径**：该机型暂无公开可用的 9008/EDL 引导文件，刷写前务必在电脑保留一份已验证可开机的等长回滚镜像。若刷后黑屏或无 ADB，长按 **电源 + 音量下** 进入 bootloader，执行 `fastboot reboot fastboot` 切入 `fastbootd`，再刷回已知可用的等长 `vendor_dlkm` 镜像并重启。
