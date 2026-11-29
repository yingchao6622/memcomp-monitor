# memcomp 监视器

一个 Material You 风格的 Android 应用，用来查看 [memcomp](https://github.com/nakixii/memcomp) 内存压缩的实时状态。
memcomp 替代了 zram，不建块设备，所以看不到 `/sys/block/zram0`；它的统计在 `/sys/kernel/mm/memcomp/`。

## 显示内容

- 压缩比（原始 ÷ 压缩后）、有效压缩比（原始 ÷ 池占用）、约节省内存
- 原始数据、压缩后大小、zsmalloc 池占用、压缩算法
- 原始数据和池占用的实时曲线（1s / 2s / 5s 刷新）
- 总内存、可用内存、池占比、swap 用量
- 内核开启 `CONFIG_MEMCOMP_DEBUG_STATS=y` 时显示详细计数器：同值页、未压缩页、shmem 页、写回 swap、不可压缩、压缩失败等
- memcomp 内核提供 `/sys/kernel/mm/memcomp/sddc` 时，显示其中全部字段（alias、delta、delta 大小、索引和 slab 占用等）
- 使用 Crystal HybridSwap 内核（zram + SDDC，例如 whitewhale0612 的 OnePlus SM8750 内核）时，读取 `/sys/block/zram*/sddc_stat`，显示 SDDC 当前节省、alias / delta 数量与大小、命中率、观察队列和失败计数；没有这个节点时不显示该卡片
- 原始输出，方便核对

## 要求

- 内核启用了 `CONFIG_MEMCOMP=y`
- root（KernelSU / Magisk / APatch 均可）。普通应用会被 SELinux 拦住，读不了 sysfs。
- Android 8.0 及以上；Android 12+ 跟随壁纸取色

## 获取 APK

每次推送到 `main`，GitHub Actions 会编译出 APK，在 Actions 运行页面底部的 Artifacts 里下载 `memcomp-monitor-apk`。
推送 `v*` 标签时还会创建 Release 并附上 APK。

所有版本都用仓库里的 `keystore/monitor.jks` 签名，所以新版本可以直接覆盖安装。这把密钥是公开的，只适合自用。

## 注意

`stat` 里的原始数据和压缩后两项包含已写回 swap 的条目，不等于当前占用的 RAM；“约节省内存”按 原始数据 − 池占用 估算，仅作参考。
