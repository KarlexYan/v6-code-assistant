package com.ims.code.enhanced;

import com.ims.code.helper.build.ProjectBuildEngine;
import com.ims.code.helper.config.ImsProjectSettings;
import com.ims.code.helper.generator.ModuleType;
import com.ims.code.helper.util.ConfigGate;
import com.ims.code.helper.util.ImsCodeHelper;
import com.intellij.openapi.project.Project;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;

import java.util.ArrayList;
import java.util.List;

/**
 * 原插件（com.ims.code.helper）的调用垫片。
 *
 * <p>原插件大量使用 Kotlin 的 internal 可见性，Kotlin 编译器跨模块会做可见性检查；
 * javac 不检查 Kotlin 的 internal，因此这里用 Java 包一层，Kotlin 侧只调本类。</p>
 */
public final class Bridge {

    private Bridge() {
    }

    public static boolean requireConfigured(Project project) {
        return ConfigGate.INSTANCE.requireConfigured(project);
    }

    public static String serverPath(Project project) {
        return ImsProjectSettings.Companion.getInstance(project).getServerPath();
    }

    public static String webPath(Project project) {
        return ImsProjectSettings.Companion.getInstance(project).getWebPath();
    }

    public static String pdaPath(Project project) {
        return ImsProjectSettings.Companion.getInstance(project).getPdaPath();
    }

    public static String padPath(Project project) {
        return ImsProjectSettings.Companion.getInstance(project).getPadPath();
    }

    public static String projectCode(Project project) {
        return ImsProjectSettings.Companion.getInstance(project).getProjectCode();
    }

    /** 读取 Server 当前项目版本；读不到返回空串。 */
    public static String currentServerVersion(Project project, String serverPath) {
        return ImsCodeHelper.INSTANCE.getServerProjectVersion(project, serverPath, "");
    }

    public static String currentWebVersion(String webPath) {
        return ImsCodeHelper.INSTANCE.getWebProjectVersion(webPath);
    }

    public static String currentPdaVersion(String pdaPath) {
        return ImsCodeHelper.INSTANCE.getPdaProjectVersion(pdaPath);
    }

    /** 构造一个 BuildModule。type 取 SERVER / WEB / PDA / PAD。 */
    public static Object module(String type, String path, String version) {
        return new ProjectBuildEngine.BuildModule(ModuleType.valueOf(type), path, version);
    }

    /**
     * 调用原插件的构建引擎。versionModules 传空集合即「保持当前版本」——引擎不会写任何版本号。
     */
    public static void build(Project project,
                             String outputDir,
                             List<Object> modules,
                             List<Object> versionModules,
                             Function0<Unit> onComplete) {
        new ProjectBuildEngine(project).build(
                new ProjectBuildEngine.BuildRequest(outputDir, convert(modules), convert(versionModules)),
                onComplete
        );
    }

    private static List<ProjectBuildEngine.BuildModule> convert(List<Object> raw) {
        List<ProjectBuildEngine.BuildModule> result = new ArrayList<>(raw.size());
        for (Object item : raw) {
            result.add((ProjectBuildEngine.BuildModule) item);
        }
        return result;
    }
}
