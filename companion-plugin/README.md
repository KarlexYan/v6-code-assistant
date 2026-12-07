# IMS V6 构建增强（伴生插件）

补齐官方 `IMS V6 Code Assistant`（`com.ims.code.helper`）「构建项目」的三个痛点，不改动原插件：

1. **记住输出目录** —— 上次选的目录自动回填
2. **保持当前版本** —— 勾选后不写回任何模块的版本号（引擎 `versionModules` 传空）
3. **支持 integrate-server** —— 构建后把 `lib` 下的可执行 jar 复制到输出目录（不打 zip）

macOS 上与标准模块一致：会新开一个 Terminal 窗口构建，可以看到实时输出。

## 准备

仓库不提交二进制文件，克隆后先补齐两个。

Gradle wrapper 的二进制（仓库只提交脚本）：

```bash
curl -fLo gradle/wrapper/gradle-wrapper.jar \
  https://raw.githubusercontent.com/gradle/gradle/v8.4.0/gradle/wrapper/gradle-wrapper.jar

chmod +x gradlew   # 新克隆下来可能没有可执行位
```

编译还需要一个原插件 jar（只用于编译期取符号，不会打进产物），放一份到 `libs/`：

```bash
cp ~/Library/Application\ Support/JetBrains/IntelliJIdea*/plugins/ims-v6-code-assistant-plugin/lib/instrumented-*.jar libs/
```

Windows 对应 `%APPDATA%\JetBrains\IntelliJIdea*\plugins\ims-v6-code-assistant-plugin\lib\`。详见 `libs/README.md`。

## 安装

```bash
./gradlew buildPlugin
```

产物：`build/distributions/ims-v6-build-enhanced-0.1.0.zip`

IDEA → Settings → Plugins → ⚙️ → Install Plugin from Disk → 选上面的 zip → 重启。

必须同时安装并启用 `IMS V6 Code Assistant`（本插件声明 `<depends>com.ims.code.helper</depends>`，原插件被禁用时本插件不会加载）。

## 使用

Tools → **构建项目（增强）**

- 输出目录：默认 `dist`，之后记住上次选择
- 版本号：默认填当前版本；「保持当前版本」默认勾选，勾着时版本框禁用、不写任何文件
- 构建模块：server / web / pda / pad 走原插件引擎（同样的进度条、打包规则、通知）；integrate-server 由本插件执行项目里的 `make`（缺失时回退 `mvn clean install`），完成后把 `target/integrate-server/lib/*.jar` 复制到输出目录
- 清理：对话框内「清理所选模块」，macOS 执行 `clean`，Windows 执行 `clean.bat`，没有脚本的模块报告跳过

勾选 integrate-server 时先构建它，完成后（除非被取消）再交给原引擎构建其余模块，顺序固定、不依赖引擎回调。

integrate-server 目录按以下顺序自动识别：`server` 的同级目录 → 项目根 → 项目根下一级子目录。

构建成功后会在访达中选中产物。

## 实现说明

- `Bridge.java`：调用原插件的垫片。原插件大量使用 Kotlin `internal`，Kotlin 编译器跨模块会拦截，因此用 Java 调（javac 不检查 Kotlin 的 internal）。
- `libs/` 下的原插件 jar 仅作 `compileOnly`，不会打进产物；运行期由 `<depends>` 提供。
- integrate-server 没有走原引擎：`ModuleType` 是封闭枚举，外部无法扩展。
- `EnvSupport`：IDEA 从 Dock 启动时环境里没有 `JAVA_HOME`、PATH 不含 sdkman，直接调 `mvn` 会几十毫秒内失败，因此向登录 shell 借用环境后注入子进程。

## 已知限制

- 原插件的「构建项目」菜单项不受影响，仍然使用旧对话框；本插件是并行入口。
- 依赖原插件的内部 API（`ProjectBuildEngine`、`ImsProjectSettings`、`ImsCodeHelper`），原插件重命名或改签名会导致本插件失效。
- 取消 IDEA 进度条只会停止本插件的后续步骤，终端里已经开始的构建会继续跑完（与原插件行为一致）。
