# 隔离协议工具（W08）

在插件根目录使用 JDK 25 与 Python 3。工具按预期哈希验证代理、Paper 和提供的引用 JAR；`ref/` 和已有运行目录只读，生成文件写 `build/w08-probe/`。夹具在新回环运行目录使用合成输入、自行停机；不是发布支持的 provider，不证明正版身份。探针、夹具进程和依赖不打包进普通插件。

## 原生选服候选

`prepare_transfer_p1.py` 的 `--source`、`--proxy` 使用已审阅 W08-P 的精确源与 JAR（父 SHA-256 `23f613dbb4264197763d3c06590f4bee2a966eddaa72f3d6ed6841f884ac45c0`）；两个编译依赖也按固定 SHA-256 验证。不选择未知的同名制品。仅输出候选、源补丁和 `manifest.json`，不替换现有代理。

```powershell
python tools/w08-probe/prepare_transfer_p1.py --java-home <jdk25> --source <reviewed-P-source> --proxy <reviewed-P-jar> --checker <checker-qual-3.53.0.jar> --annotations <annotations-26.0.2-1.jar>
```

输出 `build/w08-probe/native-cutover/velocity-LASVC-NATIVE-CUTOVER-CANDIDATE.jar`；当前候选 digest 为 `07240726db4cd6bc4b84b8588fda9aa437e5bf7c2bf38f0f7c2d3dbbfd58208e`，Gradle 与适配器均核对。见[配套插件构建](../development/build.md#配套原生候选)。夹具用包和旧 P 的观察接口与该候选的准入接口不等价。

## 原版 API 与引用探针

```powershell
.\gradlew.bat build w08ProbeJar --no-daemon --console=plain
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME"
```

`run.py` 默认固定 Velocity 4.1.0 build 22；`--velocity-reference 4.1.0-SNAPSHOT-16` 选择另一快照。`--correlation` 观测公开 Profile/Player 对象关联，`--early-outcomes` 观测早期结果。探针在后端之前拒绝玩家；看生成的 `evidence.json`、`proxy-output.log`，不能以进程启动推断结果。

```powershell
python tools/w08-probe/inspect_artifacts.py ref/limboapi-1.1.27-SNAPSHOT.jar ref/Rememberme-1.1.jar --output build/w08-ref-inventory.json
.\gradlew.bat build w08ProbeJar w08LimboProbeJar verifyW08RefArtifacts --offline --no-daemon --console=plain
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME"
```

Paper 路线使用固定 Paper API／制品、供给的 DeluxeHub、ViaVersion 和 ViaBackwards，并从锁定 Node/npm 依赖树构建客户端：

```powershell
python tools/w08-probe/prepare_paper_client.py
python tools/w08-probe/prepare_paper_api.py
.\gradlew.bat build w08ProbeJar w08LimboProbeJar w08PaperProbeJar w08PaperGatewayProbeJar --offline --no-daemon --console=plain
python tools/w08-probe/run_paper_ref.py --java-home "$env:JAVA_HOME"
python tools/w08-probe/run_paper_gateway.py --java-home "$env:JAVA_HOME"
```

## 历史隔离开发路线

- E/F overlay 用 `prepare_native_hook.py --verify-rebuild`，以 `run.py --native-hook` 选择；F 再加 `--native-lifecycle`。与[固定完整源码构建](../../../tools/w08-probe/native-hook/SOURCE-BUILD.md)有别。[H 审阅包](../../../tools/w08-probe/native-hook/REVIEW-BUNDLE.md)记录导出、核验和重建；不得改写已经散列的包内容。
- J/K 的生命周期、容量、拒绝及 consumer 执行使用 `run_native_lifecycle_i.py`、`prepare_native_admission.py`、`prepare_native_consumer.py`、`run_native_consumer.py`；构建工具检查各 `review.json`，参数见各 `--help`。
- `run_native_fact_bridge.py`、`run_native_journal.py`、`run_native_liveness.py` 的 collector 与本地回执不能替代 LAS LOG 业务权威。
- P adapter 的 in-process fixture 用 `prepare_login_adapter.py`、`run_login_adapter.py`；真实 HTTP/PostgreSQL 夹具见[隔离后端联调](laslog-integration.md)。
