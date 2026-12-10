# EtaX 工作区约定

## 版本号规范

- 每次添加新功能（或基于上次已提交/已构建版本准备新的构建与提交）时，必须同步升级 `app/build.gradle.kts` 中 `android.defaultConfig` 的 `versionName`（小版本号递增）和 `versionCode`。
- EtaX 保持独立的单调语义化版本序列，不采用上游 Eta 的日期编码：
  - `versionName` 沿 `2.0.x` 递增（例如 `2.0.4` → `2.0.5`）。
  - `versionCode` 严格对应 `MAJOR * 10000 + MINOR * 100 + PATCH`（例如 `20004` → `20005`）。
- 在构建 Release APK 或提交包含新功能的改动前，务必核对 `versionName` 与 `versionCode` 已高于上一版本。
