# SourceHub TV — GitHub Actions 配置说明

> 配置文件：`.github/workflows/release.yml`
> 关联文件：`version.properties`、`keystore.properties.example`、`app/build.gradle`、`.gitignore`
> 配套文档：《安全加固与密钥托管说明.md》（密钥生成、离线托管、网络安全策略）

---

## 一、这个工作流做什么

一句话：**打 `v*` 标签（或手动触发）→ 从 Secrets 还原 release 签名密钥 → 构建签名 release 包 → 验签 → 归档产物 → 创建 GitHub Release**。

| 项目 | 值 |
|---|---|
| 工作流名称 | `Release Build` |
| 触发方式 | 推送 `v*` 标签 / Actions 页手动触发（`workflow_dispatch`） |
| 运行环境 | `ubuntu-latest` |
| 仓库权限 | `contents: write`（仅用于创建 Release） |
| 产物保留期 | 90 天 |
| 归档内容 | 签名 APK、签名指纹 `signature.txt`、R8 `mapping.txt` |

设计原则：**仓库里不放任何密钥或密码**。签名材料全部由 GitHub Secrets 在运行时注入，通过环境变量覆盖 Gradle 本地配置。

---

## 二、触发方式

### 2.1 标签触发（正式发版）

```bash
git tag v1.1.0
git push origin v1.1.0
```

- 只有匹配 `v*` 的标签会触发；普通分支 push **不会**触发本工作流。
- `versionName` 取标签名去掉 `v` 前缀（`v1.1.0` → `1.1.0`）。
- 触发后自动创建 GitHub Release，附带 APK 与签名指纹。

### 2.2 手动触发（验证构建 / 临时出包）

Actions 页 → `Release Build` → `Run workflow` → 可填 `version_name`（如 `1.1.0`）。

- 填了 `version_name`：用它作为 `versionName`。
- 留空：回退读取 `version.properties` 里的 `versionName`。
- 手动触发 **不会**创建 GitHub Release（仅有产物归档），因为 `Create GitHub Release` 步骤限定 `startsWith(github.ref, 'refs/tags/')`。

---

## 三、前置条件（首次配置必做）

### 3.1 添加 git remote

仓库当前**无 remote**，workflow 不会生效。先执行：

```bash
git remote add origin <你的仓库地址>
git push -u origin main
```

### 3.2 配置四个 Secrets

在仓库 **Settings → Secrets and variables → Actions → New repository secret** 添加：

| Secret 名 | 值 | 获取方式 |
|---|---|---|
| `SOURCEHUB_KEYSTORE_B64` | 密钥库 base64 | `base64 -w0 app/keystore/sourcehub-release.jks`（Linux/Mac）；Windows 用 `certutil -encode` |
| `SOURCEHUB_STORE_PASSWORD` | store 密码 | 本地 `keystore.properties` 的 `storePassword` |
| `SOURCEHUB_KEY_ALIAS` | 别名 | 本地 `keystore.properties` 的 `keyAlias` |
| `SOURCEHUB_KEY_PASSWORD` | key 密码 | 本地 `keystore.properties` 的 `keyPassword` |

> `keystore.properties` 与 `*.jks` 已在 `.gitignore` 中排除，切勿提交。密钥库生成与离线备份见《安全加固与密钥托管说明.md》第三节。

---

## 四、执行步骤逐条解读

| # | 步骤 | 作用与要点 |
|---|---|---|
| 1 | `Checkout` | `actions/checkout@v4` 拉取源码 |
| 2 | `Set up JDK 17` | Temurin JDK 17，与 `build.gradle` 的 `sourceCompatibility JavaVersion.VERSION_17` 对齐 |
| 3 | `Setup Gradle` | `gradle/actions/setup-gradle@v3` 配置 Gradle 并缓存依赖 |
| 4 | `Restore release keystore` | 将 `SOURCEHUB_KEYSTORE_B64` base64 解码到 `app/keystore/sourcehub-release.jks`，并用 `test -s` 校验非空 |
| 5 | `Make gradlew executable` | `chmod +x gradlew`（Git 可能未保留执行位） |
| 6 | `Resolve version` | 计算 `versionName` / `versionCode`，写入 `$GITHUB_OUTPUT` |
| 7 | `Build signed release` | 注入签名与版本环境变量，`./gradlew assembleRelease --no-daemon` |
| 8 | `Verify signature` | `apksigner verify --print-certs`，把 `Signer` / `SHA-256` 行 tee 到 `signature.txt` |
| 9 | `Rename APK with version` | 复制为 `NeoVideo-<版本名>-<版本号>-release.apk`，路径写入 `$GITHUB_ENV` |
| 10 | `Upload release artifact` | `actions/upload-artifact@v4`，归档 APK + `signature.txt` + `mapping.txt`，保留 90 天 |
| 11 | `Create GitHub Release` | 仅标签触发时执行，`softprops/action-gh-release@v2`，release 正文用 `signature.txt` |

### 4.1 版本号解析逻辑（步骤 6）

按优先级依次判断：

```
手动触发且填了 version_name  →  versionName = 输入值
否则标签触发（v*）           →  versionName = 标签名去掉 v
否则                         →  versionName = grep 自 version.properties
```

`versionCode` 统一取 `${{ github.run_number }}`（CI 运行序号），**不修改仓库文件**。

### 4.2 环境变量如何覆盖本地配置（步骤 7）

`app/build.gradle` 采用「环境变量优先，本地 properties 兜底」：

```groovy
def ksStoreFile = System.getenv('SOURCEHUB_STORE_FILE') ?: keystoreProperties['storeFile']
def appVersionCode = (System.getenv('SOURCEHUB_VERSION_CODE') ?: versionProperties['versionCode']) as int
```

CI 注入的六个变量：

| 变量 | 来源 | 消费方 |
|---|---|---|
| `SOURCEHUB_STORE_FILE` | 固定 `app/keystore/sourcehub-release.jks` | 签名配置 `storeFile` |
| `SOURCEHUB_STORE_PASSWORD` | Secret | `storePassword` |
| `SOURCEHUB_KEY_ALIAS` | Secret | `keyAlias` |
| `SOURCEHUB_KEY_PASSWORD` | Secret | `keyPassword` |
| `SOURCEHUB_VERSION_CODE` | `steps.ver.outputs.code` | `versionCode` |
| `SOURCEHUB_VERSION_NAME` | `steps.ver.outputs.name` | `versionName` |

四个签名变量齐全时 `hasReleaseKeystore = true`，`buildTypes.release` 才挂上 `signingConfigs.release`，并启用 v1+v2+v3 完整签名。release 同时开启 `minifyEnabled`（R8）与 `shrinkResources`。

### 4.3 为什么归档 `mapping.txt`

release 开启 R8 混淆后，线上崩溃栈是混淆后的类名/方法名。`mapping.txt` 是反混淆的唯一凭据，与 APK **同一批次**归档才能对得上。排查线上崩溃时需取对应版本的 mapping 还原堆栈。

---

## 五、完整发版流程 SOP

```bash
# 1) 改版本号（version.properties 是本地单一来源）
#    versionCode=3
#    versionName=1.1.1

# 2) 本地验证（可选但推荐）
./gradlew clean assembleRelease test --no-daemon

# 3) 提交并打标签
git add version.properties
git commit -m "chore: bump version to 1.1.1"
git tag v1.1.1
git push origin main --tags

# 4) Actions 页确认 Release Build 运行成功

# 5) 下载产物验证
#    apksigner verify --print-certs NeoVideo-1.1.1-<code>-release.apk
#    对比签名 SHA-256 与内置指纹 31072bb3...（见安全加固文档）
```

---

## 六、已知问题与改进建议

以下问题基于当前 `release.yml` 与 `build.gradle` 的逐行核对，供后续优化参考：

1. **产物命名与应用名不一致**：产物为 `NeoVideo-*`，而 `applicationId` / `namespace` 均为 `com.sourcehub.tv`（SourceHub TV）。`NeoVideo` 疑为历史项目名，如需统一改 `release.yml` 第 82、90 行即可。

2. **签名验证硬编码 build-tools 版本**：第 76 行写死 `$ANDROID_HOME/build-tools/36.0.0/apksigner`。若 runner 预装或 AGP 下载的 build-tools 版本不同，验签步骤会失败。建议改为动态取最新版本：
   ```bash
   APKSIGNER=$(find "$ANDROID_HOME/build-tools" -name apksigner -type f | sort -V | tail -1)
   "$APKSIGNER" verify --print-certs "$APK"
   ```

3. **缺少持续集成检查**：当前只有 release 工作流，普通 push / PR 不跑单测。建议新增 `ci.yml`，在 push / PR 时执行 `./gradlew test`，与「改动后跑全量回归」的约定对齐。

4. **`versionCode` 用 `run_number` 的边界**：重跑或删除 workflow run 可能造成版本号跳跃/不连续。当前可接受；若需严格递增，可改为基于 tag 语义或独立计数器。

5. ** Secrets 轮换**：密钥泄露或过期时需同时更新本地密钥库、四个 Secrets，以及 `SecurityLogic` 内置的签名指纹（见安全加固文档第五节），否则 release 包会被防篡改逻辑判定为非法签名。

---

## 七、排查清单

| 现象 | 可能原因 | 处理 |
|---|---|---|
| 推标签没触发 | 无 remote / 标签不带 `v` / 未 push `--tags` | 检查 remote 与标签名，重推 |
| `keystore empty` | `SOURCEHUB_KEYSTORE_B64` 未配或 base64 有误 | 重新生成并覆盖 Secret |
| 签名验证失败 | build-tools 版本不匹配 / APK 未签名 | 按 6.2 动态查找 apksigner；确认四个签名变量齐全 |
| 打标签但没创建 Release | `contents` 权限不足 / 非标签触发 | 确认 `permissions: contents: write`，且确为 `refs/tags/` |
| Release 包安装后被判篡改 | 签名指纹与 `SecurityLogic` 内置值不符 | 用 `signature.txt` 核对指纹，同步更新内置值 |
| 产物下载后崩溃栈看不懂 | 未取对应批次 `mapping.txt` | 在 Artifact 中按版本名取 mapping 反混淆 |
