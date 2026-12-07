# 编译期依赖

本目录用于存放 **IMS V6 Code Assistant（com.ims.code.helper）** 的插件 jar，只在编译期使用（`compileOnly`），不会打进本插件的产物。

仓库不提交这个 jar（第三方二进制、体积较大），克隆后需要自己放一份进来：

```bash
# 从已安装的 IDEA 插件目录复制
cp ~/Library/Application\ Support/JetBrains/IntelliJIdea*/plugins/ims-v6-code-assistant-plugin/lib/instrumented-*.jar libs/
```

Windows 对应路径：

```
%APPDATA%\JetBrains\IntelliJIdea*\plugins\ims-v6-code-assistant-plugin\lib\
```

目录里放哪个版本的 jar 都可以，构建时会自动包含 `libs/*.jar`。

> 若原插件升级后改了 `ProjectBuildEngine` 等类的签名，本插件需要同步调整（见 `src/main/java/com/ims/code/enhanced/Bridge.java`）。
