x86_64 也有正式包了。

## 新增
- 按 ABI 拆成 arm64 / x86 两个独立安装包（不打合成包，避免体积翻倍）：
  - `benbenyu-v0.9.27-arm64.apk` — 手机 / 平板（arm64-v8a，39.2MB）
  - `benbenyu-v0.9.27-x86_64.apk` — 模拟器、Windows Subsystem for Android 等 x86 设备（41.9MB）
- CI 同时构建两个 ABI 并一起传产物

## 安装
按设备架构选一个装即可。覆盖安装沿用同一签名。

---
完整变更见 [CHANGELOG.md](https://github.com/MaizioO123/benbenyu-player/blob/main/CHANGELOG.md)。