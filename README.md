# HyperPalm

面向小米平板的第三方电容笔防误触模块。通过运行时旁路原厂触控 HAL 并在用户态接管过滤，绕开手掌触屏对笔迹的连带抑制，同时拦截手掌与指关节误触。

- **多档防误触**：按应用区分完整规则、宽松过滤与原生触控三种模式。
- **笔尖灵敏度增强**：可选低锁距补丁，缓解慢速书写时的起笔停顿（默认关闭）。
- **作用域与客户端**：支持按应用配置模式、全局生效开关、服务启停与重启、运行状态探测。

## 兼容性

- **已适配机型**：小米平板 8（`yupei`），HyperOS 4。
- **Root 环境**：KernelSU / SukiSU。
- 模块启动时校验原厂触控库特征；机型或系统版本不匹配时自动放弃挂载。

## 安装与使用

### 安装

1. 从 [Releases](https://github.com/luoyinaluo77-oss/HyperPalm/releases) 下载 `HyperPalm-*.zip`。
2. 在 KernelSU 或 SukiSU 中刷入模块并重启，模块将自动安装 **HyperPalm**。
3. 打开 HyperPalm 中的过滤服务，在「作用域」中将笔记、绘图类应用设为「完整规则模式」，或直接开启「全局生效」。

### 接地与防断触

使用普通电容笔书写时，平板需接地或使皮肤接触金属机身，受限于电容触控的物理性质，软件层面无法解决，否则手掌压屏会出现断触、无法落笔等现象。满足以下任一条件即可正常使用：

1. **插线使用**：连接电脑 USB 或插墙充电器，不受保护壳类型限制；未接市电的充电宝不具备接地效果，依然会断触。
2. **裸机 / 露边框磁吸壳**：拔电书写时，左手轻扶金属边框，或右手腕自然贴靠金属边框。
3. **戴全包塑料 / 硅胶壳拔电使用**：剪一条 3–5 mm 宽的黑色导电布胶带，一端压在壳内金属中框上，另一端绕至壳外手腕或左手自然可接触的位置。
4. **导电桌垫**：若不改壳也不扶边框，可将平板置于金属桌面或防静电桌垫上，书写时小臂自然压在垫面上导通。

### 应急恢复

触控异常时，可通过 ADB 恢复原厂触控：

```sh
adb shell su -c "sh /data/adb/modules/hyperpad_touch/scripts/force_off.sh"
```

或在 Root 管理器中禁用、卸载模块后重启设备。

## 构建

完整工具链要求与打包流程见 [BUILDING.md](BUILDING.md)。

- `algo/`：过滤规则状态机、守护进程 `palmd` 源码与离线回归基线。
- `docs/`：小米平板 8 触控栈逆向结论、底层校验与排查笔记。
- `hyperpad-touch-module/`：KernelSU 模块脚本与补丁配置。
- `hyperpad-touch-app/`：Android 客户端源码（Jetpack Compose + Miuix）。

```sh
# 离线回归测试
node algo/run_baseline.js --assert

# 编译 palmd 与测试目标（需 Zig 0.13.0）
ZIG=<path-to-zig-0.13.0> node algo/build.js all
```

## 实现机制

1. **HAL 旁路**：运行时读取原厂 `/odm/lib64/libtouchreport_alg.so`，在本地生成补丁副本使原厂掌拒函数直接返回，经 `bind mount` 覆盖并重启 `touchfeature-service`，将笔尖、手指与手掌触点全部上报至 `/dev/input/event10`；开启「笔尖灵敏度增强」时叠加锁距补丁。
2. **用户态过滤**：`palmd` 独占读取物理触控屏，按当前前台应用配置过滤手掌与指关节触点，经 `/dev/uinput` 注入虚拟触控屏，并透传电源与唤醒键。
3. **作用域与守护**：后台脚本监听前台应用切换过滤模式；守护进程持续检测挂载与进程状态，连续异常时自动回退原厂触控。

## 逆向与底层文档

研发过程中整理的小米平板 8（`yupei` / NT36532）触控栈逆向结论与底层踩坑文档见 [docs/REVERSE_ENGINEERING.md](docs/REVERSE_ENGINEERING.md)，包含：

- 触控栈分层、`event10` 数据特征、起笔锁距（`get_lock_dis`）与浮地断触（LGM）实测结论；
- `libtouchreport_alg.so` / `libtouchreport_hal.so` 函数地址、结构体偏移与 `ITouchFeature` AIDL 协议附录；
- `nt36532_touch.ko` 原始热图（40×60）与诊断驱动补丁说明；
- NT36532 固件双头双 CRC 算法，以及 `vendor_dlkm` / `erofs` / AVB / `dm-verity` 分区刷写避坑记录。

## 致谢

- [Miuix](https://github.com/compose-miuix-ui/miuix)：Android 客户端 UI 组件库。
- [notevenwronglx-maker/mumu-notes](https://github.com/notevenwronglx-maker/mumu-notes)：参考了结合尺寸与运动的边缘判定、书写期并发触点抑制及掌锚点思路。
- [Fergcl/Trazo](https://github.com/Fergcl/Trazo)：参考了掌区附近静止新轨迹抑制、候选位移确认及抬掌残影衰减思路。
- [MiCode/vendor_xiaomi_proprietary_touch-driver](https://github.com/MiCode/vendor_xiaomi_proprietary_touch-driver/tree/yupei-w-oss)：提供了为数不多的参考代码。

## 免责声明

- 本项目面向已解锁 Bootloader 并获取 Root 权限的设备，涉及系统模块刷入与触控服务运行时替换；操作不当或系统版本变更可能导致触控失效、无法开机、OTA 失败、数据丢失或保修失效，使用前请自行备份重要数据。
- 本项目仅供个人在合法拥有处置权的设备上学习与研究使用，请遵守所在地法律法规。
- 本软件按“现状”（AS IS）提供，不附带任何明示或暗示的担保（包括但不限于适销性、特定用途适用性与兼容性承诺）。
- 作者及贡献者不对因使用、修改或分发本项目造成的任何直接、间接或附带损失承担责任，亦不承担持续维护或技术支持义务。
- 本项目与小米（Xiaomi）、Miuix 及其他第三方组件作者无任何隶属、授权或官方背书关系。

## 开源协议

本项目采用 **GNU General Public License v3.0 only** 协议开源，详见 [LICENSE](LICENSE)。
